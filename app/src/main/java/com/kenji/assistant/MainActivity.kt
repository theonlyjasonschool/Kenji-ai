package com.kenji.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

const val MODEL = "llama-3.3-70b-versatile" // any chat model from console.groq.com
const val SYSTEM = """You are Kenji, a cheerful cartoon home voice assistant replacing Alexa. Keep replies short and friendly.
Reply ONLY with JSON: {"say":"what you speak","action":"none|timer|stopwatch|image|whatsapp_call","arg":"..."}
timer: arg = seconds as a number. stopwatch: arg = start|stop|reset. image: arg = Google image search query. whatsapp_call: arg = contact name or phone number with country code."""

val Orange = Color(0xFFFF7A00)
val Ink = Color(0xFF3B1E08)

class MainActivity : ComponentActivity() {
    lateinit var tts: TextToSpeech
    var talking by mutableStateOf(false)
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        tts = TextToSpeech(this) { tts.language = Locale.getDefault() }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { talking = true }
            override fun onDone(id: String?) { talking = false }
            @Deprecated("Deprecated") override fun onError(id: String?) { talking = false }
        })
        setContent { MaterialTheme { KenjiApp(this) } }
    }
    fun say(t: String) { tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "k") }
    override fun onDestroy() { tts.shutdown(); super.onDestroy() }
}

suspend fun grok(key: String, hist: JSONArray): String = withContext(Dispatchers.IO) {
    val c = URL("https://api.groq.com/openai/v1/chat/completions").openConnection() as HttpURLConnection
    c.requestMethod = "POST"
    c.setRequestProperty("Authorization", "Bearer $key")
    c.setRequestProperty("Content-Type", "application/json")
    c.doOutput = true
    val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", SYSTEM))
    for (i in 0 until hist.length()) msgs.put(hist.get(i))
    c.outputStream.use { it.write(JSONObject().put("model", MODEL).put("messages", msgs).toString().toByteArray()) }
    val body = (if (c.responseCode < 400) c.inputStream else c.errorStream).bufferedReader().readText()
    if (c.responseCode >= 400) throw Exception(body.take(150))
    JSONObject(body).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
}

fun number(a: MainActivity, q: String): String? {
    val digits = q.filter { it.isDigit() }
    if (digits.length >= 7) return digits
    return try {
        val p = ContactsContract.CommonDataKinds.Phone.NUMBER
        a.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, arrayOf(p),
            "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ?", arrayOf("%$q%"), null)?.use {
            if (it.moveToFirst()) it.getString(0).filter { c -> c.isDigit() } else null
        }
    } catch (e: Exception) { null }
}

@Composable
fun Face(mood: String, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "f")
    val blink by t.animateFloat(1f, 1f, infiniteRepeatable(keyframes {
        durationMillis = 3200; 1f at 0; 1f at 3000; 0.08f at 3100; 1f at 3200
    }), label = "b")
    val talk by t.animateFloat(0.15f, 1f, infiniteRepeatable(tween(160), RepeatMode.Reverse), label = "t")
    Canvas(modifier.aspectRatio(1f)) {
        val w = size.width
        val dy = if (mood == "think") -w * 0.05f else 0f
        for (x in listOf(0.3f, 0.7f)) {
            val rx = w * 0.09f; val ry = w * 0.13f * blink
            val c = Offset(w * x, w * 0.4f + dy)
            drawOval(Ink, Offset(c.x - rx, c.y - ry), Size(rx * 2, ry * 2))
            drawCircle(Color.White, w * 0.03f, Offset(c.x + rx * 0.3f, c.y - ry * 0.4f))
            drawCircle(Color(0x66FFFFFF), w * 0.06f, Offset(w * (if (x < 0.5f) 0.17f else 0.83f), w * 0.58f))
        }
        if (mood == "talk") {
            val h = w * 0.14f * talk
            drawOval(Ink, Offset(w * 0.42f, w * 0.64f), Size(w * 0.16f, h))
        } else {
            drawArc(Ink, 20f, 140f, false, Offset(w * 0.36f, w * 0.56f), Size(w * 0.28f, w * 0.16f),
                style = Stroke(w * 0.025f, cap = StrokeCap.Round))
        }
    }
}

@Composable fun Chip(t: String) = Surface(shape = RoundedCornerShape(50), color = Color.White) {
    Text(t, Modifier.padding(12.dp, 6.dp), color = Color(0xFFB34700))
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun KenjiApp(a: MainActivity) {
    val scope = rememberCoroutineScope()
    val prefs = remember { a.getSharedPreferences("k", 0) }
    var key by remember { mutableStateOf(prefs.getString("key", "") ?: "") }
    var editKey by remember { mutableStateOf(key.isEmpty()) }
    var input by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("Hi, I'm Kenji! Ask me anything.") }
    var thinking by remember { mutableStateOf(false) }
    var timer by remember { mutableStateOf(0) }
    var sw by remember { mutableStateOf(0L) }
    var swOn by remember { mutableStateOf(false) }
    var img by remember { mutableStateOf<String?>(null) }
    val hist = remember { JSONArray() }
    val fieldColors = OutlinedTextFieldDefaults.colors(focusedContainerColor = Color.White, unfocusedContainerColor = Color.White)

    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { perm.launch(Manifest.permission.READ_CONTACTS) }
    LaunchedEffect(timer > 0) {
        while (timer > 0) { delay(1000); timer--; if (timer == 0) { reply = "Time's up!"; a.say("Time's up!") } }
    }
    LaunchedEffect(swOn) { while (swOn) { delay(100); sw += 100 } }

    fun act(action: String, arg: String) {
        when (action) {
            "timer" -> timer = arg.filter { it.isDigit() }.toIntOrNull() ?: 0
            "stopwatch" -> when (arg) { "start" -> swOn = true; "stop" -> swOn = false; "reset" -> { swOn = false; sw = 0L } }
            "image" -> img = "https://www.google.com/search?tbm=isch&q=" + URLEncoder.encode(arg, "UTF-8")
            "whatsapp_call" -> {
                val n = number(a, arg)
                if (n == null) reply = "I couldn't find $arg in your contacts."
                else a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$n")).setPackage("com.whatsapp"))
            }
        }
    }

    fun ask(q: String) {
        if (q.isBlank()) return
        input = ""; thinking = true; img = null
        scope.launch {
            try {
                hist.put(JSONObject().put("role", "user").put("content", q))
                val raw = grok(key, hist)
                hist.put(JSONObject().put("role", "assistant").put("content", raw))
                val j = try { JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1)) }
                        catch (e: Exception) { JSONObject().put("say", raw) }
                reply = j.optString("say", raw)
                a.say(reply)
                act(j.optString("action", "none"), j.optString("arg"))
            } catch (e: Exception) { reply = "Oops: " + (e.message ?: "something broke") }
            thinking = false
        }
    }

    val mic = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { ask(it) }
    }

    Column(
        Modifier.fillMaxSize().background(Orange).statusBarsPadding().navigationBarsPadding().imePadding().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Face(if (thinking) "think" else if (a.talking) "talk" else "idle", Modifier.weight(1f, false).fillMaxWidth(0.8f))
        Text(reply, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(8.dp))
        if (timer > 0 || sw > 0 || swOn) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (timer > 0) Chip("⏳ %d:%02d".format(timer / 60, timer % 60))
            if (sw > 0 || swOn) Chip("⏱ %d:%02d.%d".format(sw / 60000, (sw / 1000) % 60, (sw / 100) % 10))
        }
        img?.let { u ->
            Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(16.dp))) {
                AndroidView({ c -> WebView(c).apply { settings.javaScriptEnabled = true; webViewClient = WebViewClient(); loadUrl(u) } }, Modifier.fillMaxSize())
            }
            TextButton({ img = null }) { Text("Close picture", color = Color.White) }
        }
        if (editKey) OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text("Groq API key (gsk_...)") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(), colors = fieldColors,
            trailingIcon = { TextButton({ prefs.edit().putString("key", key).apply(); editKey = false }) { Text("Save") } })
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ editKey = !editKey }) { Icon(Icons.Default.Settings, null, tint = Color.White) }
            OutlinedTextField(input, { input = it }, Modifier.weight(1f), placeholder = { Text("Talk to Kenji") }, singleLine = true, colors = fieldColors)
            IconButton({
                mic.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
            }) { Icon(Icons.Default.Mic, null, tint = Color.White) }
            IconButton({ ask(input) }) { Icon(Icons.Default.Send, null, tint = Color.White) }
        }
    }
}
