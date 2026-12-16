package com.example.tvboxremote

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dadb.Dadb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { RemoteApp() } }
    }
}

private suspend fun adbCmd(target: String, cmd: String): Result<String> =
    withContext(Dispatchers.IO) {
        runCatching {
            val clean = target.trim()
            val host = clean.substringBefore(":")
            val port = clean.substringAfter(":", "5555").toIntOrNull() ?: 5555
            Dadb.create(host, port).use { it.shell(cmd).output.trim() }
        }
    }

private fun voiceToCmd(raw: String): String {
    val t = raw.lowercase().trim()
    return when {
        "يوتيوب" in t || "youtube" in t -> "monkey -p com.google.android.youtube.tv 1"
        "رئيسية" in t || "home" in t -> "input keyevent 3"
        "رجوع" in t || "back" in t -> "input keyevent 4"
        "ارفع" in t || "علي" in t -> "input keyevent 24"
        "اخفض" in t || "وطي" in t -> "input keyevent 25"
        "كتم" in t || "mute" in t -> "input keyevent 164"
        "اطفئ" in t || "طفي" in t -> "input keyevent 26"
        else -> "input keyevent 231"
    }
}

@Composable
fun RemoteApp() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("tv_prefs", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var ip by remember { mutableStateOf(prefs.getString("ip", "192.168.1.100") ?: "192.168.1.100") }
    var connected by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(prefs.getString("info", "غير متصل") ?: "غير متصل") }
    var voice by remember { mutableStateOf("اضغط وتحدث") }

    suspend fun refresh() {
        val df = adbCmd(ip, "df -h /data | tail -n 1")
        if (df.isSuccess) {
            connected = true
            info = "متصل: ${df.getOrDefault("")}"
            prefs.edit().putString("ip", ip).putString("info", info).apply()
        } else {
            connected = false
        }
    }

    LaunchedEffect(ip) {
        while (true) {
            refresh()
            delay(3000)
        }
    }

    val sr = remember { SpeechRecognizer.createSpeechRecognizer(ctx) }
    DisposableEffect(sr) {
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { voice = "جاري الاستماع..." }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(e: Int) { voice = "خطأ صوت: $e" }
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(t: Int, p: Bundle?) {}
            override fun onResults(r: Bundle?) {
                val spoken = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (spoken.isNotBlank()) {
                    voice = spoken
                    scope.launch { adbCmd(ip, voiceToCmd(spoken)) }
                }
            }
        })
        onDispose { sr.destroy() }
    }

    val startVoice = {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-MA")
        }
        sr.startListening(i)
    }

    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startVoice() else voice = "يلزم إذن الميكروفون"
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(if (connected) "متصل بـ $ip" else "غير متصل (إعادة محاولة تلقائية)")
        Text(info)
        OutlinedTextField(ip, { ip = it.trim() }, label = { Text("IP أو IP:PORT") }, singleLine = true)
        Button({ scope.launch { refresh() } }) { Text("اتصال مباشر") }
        Button({
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                startVoice() else askMic.launch(Manifest.permission.RECORD_AUDIO)
        }) { Text("المساعد الصوتي") }
        Text(voice)
        Button({ scope.launch { adbCmd(ip, "input keyevent 19") } }) { Text("أعلى") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ scope.launch { adbCmd(ip, "input keyevent 21") } }) { Text("يسار") }
            Button({ scope.launch { adbCmd(ip, "input keyevent 23") } }) { Text("موافق") }
            Button({ scope.launch { adbCmd(ip, "input keyevent 22") } }) { Text("يمين") }
        }
        Button({ scope.launch { adbCmd(ip, "input keyevent 20") } }) { Text("أسفل") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ scope.launch { adbCmd(ip, "input keyevent 4") } }) { Text("رجوع") }
            OutlinedButton({ scope.launch { adbCmd(ip, "input keyevent 3") } }) { Text("رئيسية") }
            OutlinedButton({ scope.launch { adbCmd(ip, "input keyevent 25") } }) { Text("صوت -") }
            OutlinedButton({ scope.launch { adbCmd(ip, "input keyevent 24") } }) { Text("صوت +") }
        }
    }
}
