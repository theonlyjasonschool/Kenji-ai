package com.kenji.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Date
import java.util.Locale
import kotlin.random.Random

val Red = Color(0xFFFF1A1A)
val WAKE = listOf("kenji", "kenjy", "kengi", "kenzi", "kinji", "kenchi", "kanji", "henji")

fun system() = """You are Kenji, a friendly home voice assistant that replaces Alexa. Keep replies short (1-2 sentences). Now: ${Date()}.
Reply ONLY with JSON: {"say":"what you speak","emotion":"neutral|happy|sad|angry|confused|surprised|sleepy|excited|scared|suspicious","action":"none|timer|stopwatch|image|whatsapp_call","arg":"..."}
Pick the emotion that fits your answer. timer: arg = seconds as a number. stopwatch: arg = start|stop|reset. image: arg = Google image search query. whatsapp_call: arg = contact name or phone number with country code."""

class MainActivity : ComponentActivity() {
    lateinit var tts: TextToSpeech
    var sr: SpeechRecognizer? = null
    val scope = MainScope()
    val h = Handler(Looper.getMainLooper())
    var emotion by mutableStateOf("neutral")
    var level by mutableStateOf(0f)
    var timer by mutableStateOf(0)
    var sw by mutableStateOf(0L)
    var swOn by mutableStateOf(false)
    var img by mutableStateOf<String?>(null)
    var cmd = false
    var busy = false
    var micOk = false
    var timerJob: Job? = null
    var swJob: Job? = null
    val hist = JSONArray()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        tts = TextToSpeech(this) { tts.language = Locale.getDefault() }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { h.post { resume() } }
            @Deprecated("Deprecated") override fun onError(id: String?) { h.post { resume() } }
        })
        makeSr()
        setContent { MaterialTheme { KenjiApp(this) } }
    }

    var fails = 0
    var active = false
    val listener = object : RecognitionListener {
        override fun onReadyForSpeech(p: Bundle?) {}
        override fun onBeginningOfSpeech() { fails = 0 }
        override fun onBufferReceived(b: ByteArray?) {}
        override fun onEvent(t: Int, b: Bundle?) {}
        override fun onEndOfSpeech() { level = 0f }
        override fun onRmsChanged(rms: Float) { level = ((rms + 2f) / 12f).coerceIn(0f, 1f) }
        override fun onError(e: Int) {
            active = false; level = 0f
            if (busy) return
            if (e == 6 || e == 7) { // silence / no match: normal, just go again
                if (cmd) { cmd = false; emotion = "neutral" }
                again(300L)
            } else if (e == 9) { // no mic permission: stop looping
            } else if (e == 5 || e == 8) { // client error / busy: rebuild the recognizer
                fails++; makeSr(); again(minOf(600L * fails, 5000L))
            } else { fails++; again(minOf(1000L * fails, 8000L)) }
        }
        override fun onPartialResults(b: Bundle?) {
            if (!cmd && !busy && hasWake(text(b))) emotion = "listening"
        }
        override fun onResults(b: Bundle?) {
            active = false; level = 0f
            if (busy) return
            val t = text(b)
            if (!cmd) {
                if (hasWake(t)) heard(t) else { emotion = "neutral"; again(300L) }
            } else if (t.isBlank()) resume() else handle(t)
        }
    }

    fun makeSr() {
        try { sr?.destroy() } catch (e: Exception) {}
        active = false
        sr = if (SpeechRecognizer.isRecognitionAvailable(this))
            SpeechRecognizer.createSpeechRecognizer(this).also { it.setRecognitionListener(listener) } else null
    }

    fun text(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.lowercase() ?: ""
    fun hasWake(t: String) = WAKE.any { t.contains(it) }
    fun again(ms: Long) { h.postDelayed({ listen() }, ms) }
    fun again(ms: Int) = again(ms.toLong())

    fun listen() {
        if (!micOk || busy || active) return
        val r = sr ?: return
        active = true
        try {
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L))
        } catch (e: Exception) { active = false; makeSr(); again(1000L) }
    }

    fun stopEars() { try { sr?.cancel() } catch (e: Exception) {}; active = false }

    fun resume() { busy = false; cmd = false; emotion = "neutral"; stopEars(); again(400L) }

    fun tap() { // mic button: skip the wake word
        busy = false; cmd = true; emotion = "listening"; stopEars(); again(250L)
    }

    fun heard(t: String) {
        val w = WAKE.filter { t.contains(it) }.minByOrNull { t.indexOf(it) } ?: return
        val rest = t.substring(t.indexOf(w) + w.length).trim()
        if (rest.length > 3) handle(rest) else { cmd = true; emotion = "listening"; again(150) }
    }

    fun handle(q: String) {
        busy = true; cmd = false; emotion = "thinking"; stopEars()
        scope.launch {
            var say: String
            try {
                hist.put(JSONObject().put("role", "user").put("content", q))
                while (hist.length() > 12) hist.remove(0)
                val raw = ask()
                hist.put(JSONObject().put("role", "assistant").put("content", raw))
                val j = try { JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1)) }
                        catch (e: Exception) { JSONObject().put("say", raw) }
                emotion = j.optString("emotion", "neutral")
                say = j.optString("say", raw)
                say = act(j.optString("action", "none"), j.optString("arg")) ?: say
            } catch (e: Exception) { emotion = "sad"; say = "Sorry, I can't think right now." }
            if (say.isBlank()) resume() else tts.speak(say, TextToSpeech.QUEUE_FLUSH, null, "k")
        }
    }

    suspend fun ask(): String = withContext(Dispatchers.IO) {
        val c = URL("https://text.pollinations.ai/openai").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 45000
        c.setRequestProperty("Content-Type", "application/json")
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", system()))
        for (i in 0 until hist.length()) msgs.put(hist.get(i))
        c.outputStream.use { it.write(JSONObject().put("model", "openai").put("messages", msgs).toString().toByteArray()) }
        val body = (if (c.responseCode < 400) c.inputStream else c.errorStream).bufferedReader().readText()
        if (c.responseCode >= 400) throw Exception(body.take(100))
        JSONObject(body).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
    }

    fun announce(t: String) { busy = true; stopEars(); emotion = "excited"; tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "k") }

    fun act(action: String, arg: String): String? {
        when (action) {
            "timer" -> {
                val sec = arg.filter { it.isDigit() }.toIntOrNull() ?: return null
                timerJob?.cancel(); timer = sec
                timerJob = scope.launch { while (timer > 0) { delay(1000); timer-- }; announce("Time's up!") }
            }
            "stopwatch" -> when (arg) {
                "start" -> { swJob?.cancel(); swOn = true; swJob = scope.launch { while (true) { delay(100); sw += 100 } } }
                "stop" -> { swJob?.cancel(); swOn = false }
                "reset" -> { swJob?.cancel(); swOn = false; sw = 0L }
            }
            "image" -> img = "https://www.google.com/search?tbm=isch&q=" + URLEncoder.encode(arg, "UTF-8")
            "whatsapp_call" -> {
                val n = number(arg) ?: return "I couldn't find that contact."
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$n")).setPackage("com.whatsapp"))
            }
        }
        return null
    }

    fun number(q: String): String? {
        val d = q.filter { it.isDigit() }
        if (d.length >= 7) return d
        return try {
            val p = ContactsContract.CommonDataKinds.Phone.NUMBER
            contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, arrayOf(p),
                "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ?", arrayOf("%$q%"), null)?.use {
                if (it.moveToFirst()) it.getString(0).filter { c -> c.isDigit() } else null
            }
        } catch (e: Exception) { null }
    }

    // silences the recognizer's start/stop beeps while the app is open
    fun beeps(mute: Boolean) {
        try {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            val d = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, d, 0)
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, d, 0)
        } catch (e: Exception) {}
    }

    override fun onResume() { super.onResume(); beeps(true); resume() }
    override fun onPause() { busy = true; stopEars(); beeps(false); super.onPause() }
    override fun onDestroy() { sr?.destroy(); tts.shutdown(); scope.cancel(); super.onDestroy() }
}

class Look(val w: Float, val h: Float, val inn: Float, val out: Float, val happy: Float, val rs: Float = 1f, val dy: Float = 0f)

fun look(e: String) = when (e) {
    "happy" -> Look(1f, 1f, 0f, 0f, 1f)
    "excited" -> Look(1.1f, 1.2f, 0f, 0f, 0.6f)
    "sad" -> Look(0.95f, 0.9f, 0f, 0.55f, 0f)
    "angry" -> Look(1f, 0.8f, 0.6f, 0.05f, 0f)
    "confused" -> Look(1f, 1f, 0.1f, 0f, 0f, rs = 0.65f, dy = -0.15f)
    "surprised" -> Look(0.85f, 1.35f, 0f, 0f, 0f)
    "scared" -> Look(0.7f, 1.3f, 0f, 0.2f, 0f)
    "sleepy" -> Look(1f, 0.9f, 0.45f, 0.45f, 0f)
    "suspicious" -> Look(1.1f, 0.7f, 0.35f, 0.35f, 0f)
    "listening" -> Look(1.05f, 1.25f, 0f, 0f, 0f)
    "thinking" -> Look(1f, 0.9f, 0.2f, 0f, 0f)
    else -> Look(1f, 1f, 0f, 0f, 0f)
}

@Composable
fun Eyes(emotion: String, level: Float, modifier: Modifier) {
    val l = look(emotion)
    val sp = tween<Float>(300)
    val w by animateFloatAsState(l.w, sp, label = "w")
    val hh by animateFloatAsState(l.h, sp, label = "h")
    val inn by animateFloatAsState(l.inn, sp, label = "i")
    val out by animateFloatAsState(l.out, sp, label = "o")
    val happy by animateFloatAsState(l.happy, sp, label = "p")
    val rs by animateFloatAsState(l.rs, sp, label = "r")
    val dy by animateFloatAsState(l.dy, sp, label = "d")
    val blink = remember { Animatable(1f) }
    val lx = remember { Animatable(0f) }
    val ly = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(Random.nextLong(2500, 5500))
            blink.animateTo(0.05f, tween(90)); blink.animateTo(1f, tween(120))
        }
    }
    LaunchedEffect(emotion) {
        while (true) {
            when (emotion) {
                "thinking" -> { lx.animateTo(0.7f, tween(400)); ly.animateTo(-0.7f, tween(400)) }
                "sad" -> { lx.animateTo(0f, tween(400)); ly.animateTo(0.6f, tween(400)) }
                "listening" -> { lx.animateTo(0f, tween(300)); ly.animateTo(0f, tween(300)) }
                else -> { lx.animateTo(Random.nextFloat() * 1.4f - 0.7f, tween(350)); ly.animateTo(Random.nextFloat() - 0.5f, tween(350)) }
            }
            delay(Random.nextLong(1800, 3500))
        }
    }
    Canvas(modifier) {
        val b = minOf(size.width, size.height * 1.5f)
        val pulse = 1f + level * 0.3f
        for (side in listOf(-1, 1)) {
            val sc = if (side == 1) rs else 1f
            val ew = b * 0.1f * w * sc
            val eh = b * 0.15f * hh * sc * blink.value * pulse
            val cx = size.width / 2 + side * b * 0.22f + lx.value * b * 0.05f
            val cy = size.height / 2 + (if (side == 1) dy * b * 0.15f else 0f) + ly.value * b * 0.04f
            drawRoundRect(Red, Offset(cx - ew, cy - eh), Size(ew * 2, eh * 2), CornerRadius(ew * 0.55f))
            val dir = -side.toFloat() // inner side of this eye
            val ix = cx + dir * (ew + 6); val ox = cx - dir * (ew + 6)
            val top = cy - eh
            val lid = Path().apply {
                moveTo(ox, top - 6); lineTo(ix, top - 6)
                lineTo(ix, top + 2 * eh * inn); lineTo(ox, top + 2 * eh * out); close()
            }
            drawPath(lid, Color.Black)
            if (happy > 0.01f) drawCircle(Color.Black, ew * 1.25f, Offset(cx, cy + eh * (2f - happy * 1.2f)))
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun KenjiApp(a: MainActivity) {
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.RECORD_AUDIO] == true) { a.micOk = true; a.resume() }
    }
    LaunchedEffect(Unit) { perm.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS)) }
    Box(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding()) {
        Eyes(a.emotion, a.level, Modifier.fillMaxSize())
        if (a.timer > 0 || a.sw > 0 || a.swOn) Row(Modifier.align(Alignment.TopCenter).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            if (a.timer > 0) Text("%d:%02d".format(a.timer / 60, a.timer % 60), color = Red, fontSize = 28.sp)
            if (a.sw > 0 || a.swOn) Text("%d:%02d.%d".format(a.sw / 60000, (a.sw / 1000) % 60, (a.sw / 100) % 10), color = Red, fontSize = 28.sp)
        }
        a.img?.let { u ->
            Box(Modifier.fillMaxSize().padding(8.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))) {
                AndroidView({ c -> WebView(c).apply { settings.javaScriptEnabled = true; webViewClient = WebViewClient(); loadUrl(u) } }, Modifier.fillMaxSize())
                IconButton({ a.img = null }, Modifier.align(Alignment.TopEnd).background(Color.Black, CircleShape)) { Icon(Icons.Default.Close, null, tint = Red) }
            }
        }
        IconButton({ a.tap() }, Modifier.align(Alignment.BottomCenter).padding(16.dp).size(64.dp).background(Color(0xFF1A1A1A), CircleShape)) {
            Icon(Icons.Default.Mic, null, tint = Red)
        }
    }
}
