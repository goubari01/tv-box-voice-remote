package com.example.tvboxremote

import android.Manifest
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dadb.Dadb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                TvRemoteScreen()
            }
        }
    }
}

private suspend fun runAdbShell(host: String, command: String): Result<String> =
    withContext(Dispatchers.IO) {
        runCatching {
            Dadb.create(host, 5555).use { adb ->
                adb.shell(command).output.trim()
            }
        }
    }

private fun voiceTextToAdbCommand(raw: String): String {
    val text = raw.lowercase().trim()
    return when {
        "يوتيوب" in text || "youtube" in text ->
            "monkey -p com.google.android.youtube.tv -c android.intent.category.LAUNCHER 1 || monkey -p com.google.android.youtube 1"
        "رئيسية" in text || "الرئيسيه" in text || "home" in text ->
            "input keyevent 3"
        "رجوع" in text || "ارجع" in text || "back" in text ->
            "input keyevent 4"
        "ارفع" in text || "علي الصوت" in text || "زود الصوت" in text ->
            "input keyevent 24; input keyevent 24"
        "اخفض" in text || "نقص الصوت" in text || "وطي الصوت" in text ->
            "input keyevent 25; input keyevent 25"
        "كتم" in text || "اسكت" in text || "mute" in text ->
            "input keyevent 164"
        "ايقاف" in text || "إيقاف" in text || "شغل" in text || "تشغيل" in text ->
            "input keyevent 85"
        "اطفئ" in text || "أطفئ" in text || "طفي" in text || "power" in text ->
            "input keyevent 26"
        "ابحث عن" in text -> {
            val query = text.substringAfter("ابحث عن").trim().replace(" ", "%s")
            "input keyevent 84 && sleep 1 && input text \"$query\" && input keyevent 66"
        }
        else -> "input keyevent 231"
    }
}

@Composable
fun TvRemoteScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var ipAddress by remember { mutableStateOf("192.168.1.100") }
    var isConnected by remember { mutableStateOf(false) }
    var statusNote by remember { mutableStateOf("غير متصل — أدخل IP جهاز Allwinner") }
    var storageText by remember { mutableStateOf("—") }
    var memoryText by remember { mutableStateOf("—") }
    var isListening by remember { mutableStateOf(false) }
    var lastVoiceText by remember { mutableStateOf("اضغط على زر الميكروفون وتحدث") }

    fun sendKey(code: Int) {
        scope.launch {
            val res = runAdbShell(ipAddress, "input keyevent $code")
            isConnected = res.isSuccess
            if (res.isFailure) {
                statusNote = "تعذّر الاتصال: ${res.exceptionOrNull()?.message ?: "خطأ شبكة"}"
            }
        }
    }

    fun refreshStats() {
        scope.launch {
            val df = runAdbShell(ipAddress, "df -h /data | tail -n 1")
            val mem = runAdbShell(ipAddress, "head -n 2 /proc/meminfo")
            if (df.isSuccess) {
                isConnected = true
                statusNote = "متصل بالجهاز ($ipAddress)"
                val parts = df.getOrDefault("").split(Regex("\\s+"))
                storageText = if (parts.size >= 4) {
                    "المتاح ${parts[3]} من ${parts[1]}"
                } else {
                    df.getOrDefault("—")
                }
                val memLines = mem.getOrDefault("").lines()
                val totalKb = Regex("\\d+").find(memLines.getOrNull(0).orEmpty())?.value?.toLongOrNull()
                val freeKb = Regex("\\d+").find(memLines.getOrNull(1).orEmpty())?.value?.toLongOrNull()
                memoryText = if (totalKb != null && freeKb != null) {
                    "المتاح ${freeKb / 1024} / ${totalKb / 1024} MB"
                } else {
                    "—"
                }
            } else {
                isConnected = false
                statusNote = "غير متصل — تأكد من تفعيل ADB على المنفذ 5555"
            }
        }
    }

    val speechRecognizer = remember { SpeechRecognizer.createSpeechRecognizer(context) }

    DisposableEffect(speechRecognizer) {
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                lastVoiceText = "جاري الاستماع..."
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { isListening = false }
            override fun onError(error: Int) {
                isListening = false
                lastVoiceText = "لم يُلتقط صوت واضح (رمز $error)"
            }
            override fun onResults(results: Bundle?) {
                isListening = false
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                if (spoken.isNotBlank()) {
                    lastVoiceText = "الأمر: $spoken"
                    val cmd = voiceTextToAdbCommand(spoken)
                    scope.launch { runAdbShell(ipAddress, cmd) }
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        onDispose { speechRecognizer.destroy() }
    }

    fun beginListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-MA")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "تحدث بأمر التحكم")
        }
        speechRecognizer.startListening(intent)
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) beginListening() else lastVoiceText = "يلزم السماح بصلاحية الميكروفون"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFEAF3FA))
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("android_tv_box", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("Allwinner", fontSize = 14.sp, color = Color(0xFF4A5B6B))

        Surface(
            color = if (isConnected) Color(0xFFD6F5E3) else Color(0xFFDDE7F0),
            shape = RoundedCornerShape(20.dp)
        ) {
            Text(
                text = if (isConnected) "متصل" else "غير متصل",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                fontWeight = FontWeight.SemiBold
            )
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFD7E6F5))
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = ipAddress,
                    onValueChange = { ipAddress = it.trim() },
                    label = { Text("عنوان IP للجهاز") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(statusNote, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { refreshStats() }) {
                        Text("إعادة الاتصال")
                    }
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("التخزين الداخلي: $storageText", fontWeight = FontWeight.Medium)
                Text("ذاكرة الوصول العشوائي: $memoryText", color = Color(0xFF4A5B6B))
            }
        }

