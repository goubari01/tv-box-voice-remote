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
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val PREFS_NAME = "tv_box_remote_prefs"
private const val KEY_LAST_IP = "last_ip"
private const val KEY_SAVED_DEVICES = "saved_devices"
private const val KEY_LAST_STORAGE = "last_storage"
private const val KEY_LAST_MEMORY = "last_memory"
private const val KEY_LAST_SEEN = "last_seen"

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

private fun parseHostAndPort(rawInput: String, defaultPort: Int = 5555): Pair<String, Int> {
    val cleaned = rawInput.trim()
    val host = cleaned.substringBefore(":").trim()
    val port = cleaned.substringAfter(":", "").toIntOrNull()?.takeIf { it in 1..65535 } ?: defaultPort
    return host to port
}

private suspend fun runAdbShell(target: String, command: String): Result<String> =
    withContext(Dispatchers.IO) {
        runCatching {
            val (host, port) = parseHostAndPort(target)
            Dadb.create(host, port).use { adb ->
                adb.shell(command).output.trim()
            }
        }
    }

private suspend fun isDirectPortReachable(target: String, timeoutMs: Int = 400): Boolean =
    withContext(Dispatchers.IO) {
        runCatching {
            val (host, port) = parseHostAndPort(target)
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }

private fun detectLocalSubnetPrefix(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .asSequence()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList().asSequence() }
        .filterIsInstance<Inet4Address>()
        .mapNotNull { it.hostAddress }
        .firstOrNull { !it.startsWith("127.") }
        ?.substringBeforeLast('.')
}.getOrNull()

private suspend fun discoverAdbDevices(subnetPrefix: String): List<String> =
    withContext(Dispatchers.IO) {
        coroutineScope {
            (1..254).chunked(32).flatMap { batch ->
                batch.map { lastOctet ->
                    async {
                        val candidate = "$subnetPrefix.$lastOctet"
                        val open = runCatching {
                            Socket().use { socket ->
                                socket.connect(InetSocketAddress(candidate, 5555), 250)
                                true
                            }
                        }.getOrDefault(false)
                        if (open) candidate else null
                    }
                }.awaitAll().filterNotNull()
            }
        }
    }

private fun loadDevices(context: Context): List<Pair<String, String>> {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val raw = prefs.getString(KEY_SAVED_DEVICES, null).orEmpty()
    val parsed = raw.lines()
        .mapNotNull { line ->
            val parts = line.split("|", limit = 2)
            if (parts.size == 2 && parts[1].isNotBlank()) parts[0] to parts[1] else null
        }
    return if (parsed.isNotEmpty()) parsed else listOf("android_tv_box" to "192.168.1.100")
}

private fun saveDevices(context: Context, devices: List<Pair<String, String>>) {
    val encoded = devices.distinctBy { it.second }.joinToString("\n") { "${it.first}|${it.second}" }
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_SAVED_DEVICES, encoded)
        .apply()
}

private fun currentTimeLabel(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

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
    val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var savedDevices by remember { mutableStateOf(loadDevices(context)) }
    var ipAddress by remember {
        mutableStateOf(
            prefs.getString(KEY_LAST_IP, null)
                ?: savedDevices.firstOrNull()?.second
                ?: "192.168.1.100"
        )
    }
    var deviceName by remember {
        mutableStateOf(
            savedDevices.firstOrNull { it.second == ipAddress }?.first ?: "android_tv_box"
        )
    }
    var isConnected by remember { mutableStateOf(false) }
    var isScanning by remember { mutableStateOf(false) }
    var lastSeen by remember { mutableStateOf(prefs.getString(KEY_LAST_SEEN, "—") ?: "—") }
    var statusNote by remember {
        mutableStateOf("يُعاد الاتصال تلقائيًا عندما يعمل التلفاز مجددًا.")
    }
    var storageText by remember { mutableStateOf(prefs.getString(KEY_LAST_STORAGE, "—") ?: "—") }
    var memoryText by remember { mutableStateOf(prefs.getString(KEY_LAST_MEMORY, "—") ?: "—") }
    var isListening by remember { mutableStateOf(false) }
    var lastVoiceText by remember { mutableStateOf("اضغط على زر الميكروفون وتحدث") }

    fun rememberDevice(label: String, target: String) {
        val cleanTarget = target.trim()
        if (cleanTarget.isBlank()) return
        val updated = (listOf(label to cleanTarget) + savedDevices.filterNot { it.second == cleanTarget })
            .take(6)
        savedDevices = updated
        saveDevices(context, updated)
        prefs.edit().putString(KEY_LAST_IP, cleanTarget).apply()
    }

    suspend fun checkAndRefresh(targetIp: String) {
        val cleanIp = targetIp.trim()
        if (cleanIp.isBlank()) return
        val df = runAdbShell(cleanIp, "df -h /data | tail -n 1")
        if (df.isSuccess) {
            val mem = runAdbShell(cleanIp, "head -n 2 /proc/meminfo")
            val model = runAdbShell(cleanIp, "getprop ro.product.model")
                .getOrDefault("")
                .ifBlank { deviceName }

            val parts = df.getOrDefault("").split(Regex("\\s+"))
            val newStorage = if (parts.size >= 4) {
                "المتاح ${parts[3]} من ${parts[1]}"
            } else {
                df.getOrDefault("—")
            }

            val memLines = mem.getOrDefault("").lines()
            val totalKb = Regex("\\d+").find(memLines.getOrNull(0).orEmpty())?.value?.toLongOrNull()
            val freeKb = Regex("\\d+").find(memLines.getOrNull(1).orEmpty())?.value?.toLongOrNull()
            val newMemory = if (totalKb != null && freeKb != null) {
                "المتاح ${freeKb / 1024} / ${totalKb / 1024} MB"
            } else {
                memoryText
            }

            val seenNow = currentTimeLabel()
            isConnected = true
            deviceName = model
            storageText = newStorage
            memoryText = newMemory
            lastSeen = seenNow
            statusNote = "متصل مباشر بالجهاز ($cleanIp)"
            rememberDevice(model, cleanIp)
            prefs.edit()
                .putString(KEY_LAST_STORAGE, newStorage)
