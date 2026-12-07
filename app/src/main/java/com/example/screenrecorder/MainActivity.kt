package com.example.screenrecorder

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.content.ContentUris
import android.provider.MediaStore
import android.provider.Settings
import android.util.DisplayMetrics
import android.widget.Toast
import java.io.IOException
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import androidx.lifecycle.lifecycleScope
import java.util.Locale

data class Recording(val uri: Uri, val name: String, val duration: Long, val size: Long)

private object ExternalLinks {
    const val WEBSITE = "https://easytechinfo.net"
    val PRIVACY_POLICY: String? = null
    val TERMS_OF_USE: String? = null
    val HELP_FEEDBACK: String? = null
}

private enum class OfflineInfoPage { PRIVACY, TERMS, HELP }

private object OfflineContent {
    const val PRIVACY_EFFECTIVE_DATE = "Effective date: December 7, 2026"
    val PRIVACY = listOf(
        "EasyTechInfo develops Easy Screen Recorder. This privacy policy describes how the app handles information while you use it.",
        "Screen capture and microphone permissions" to "To record your screen, Android requires you to approve a MediaProjection screen-capture prompt each time recording starts. The optional microphone feature requires Android’s RECORD_AUDIO permission. The app uses the microphone only when you enable it for a recording.",
        "Local storage" to "Completed recordings are saved as MP4 files in the device’s Movies/ScreenRecorder folder through Android MediaStore. The app does not upload recordings to EasyTechInfo or operate a recording backend. You can delete videos from the app; deletion removes the selected MediaStore item from the device.",
        "Collection and sharing" to "The app does not require an account and does not collect analytics, advertising identifiers, contacts, location, or recordings. Recordings are shared only when you explicitly use Android’s Share action. External destinations you open, including the official website, may have their own privacy practices.",
        "Your consent" to "Recording begins only after you approve Android’s screen-capture consent prompt and the app starts the recorder. Stop recording from the app or its floating control at any time.",
        "Privacy contact" to "No privacy contact address is configured in this build. For general information, visit https://easytechinfo.net."
    )
    val TERMS = listOf(
        "Easy Screen Recorder is provided by EasyTechInfo as a free utility for creating screen recordings on your Android device.",
        "Acceptable use" to "Use the app lawfully and only on devices and content for which you have permission. You must respect other people’s privacy, copyright, confidentiality, and any recording-consent requirements that apply where you are.",
        "Protected content and Android limitations" to "Some apps, media, secure windows, protected content, or DRM-protected material may be unavailable or appear blank because of Android and content-owner restrictions. The app cannot bypass those protections. Audio capture and microphone behavior are also subject to Android permissions and device support.",
        "Availability and responsibility" to "The app is provided on an as-available basis. Device manufacturers, Android versions, storage availability, permissions, and other software may affect recording. To the extent permitted by law, EasyTechInfo is not liable for lost, incomplete, or unavailable recordings or indirect losses arising from use of the app.",
        "Free recording and saving" to "Recording and saving videos in the app are free. Normal device, storage, network, or third-party service charges remain the user’s responsibility."
    )
    val HELP = listOf(
        "Start a recording" to "Open Home, choose 720p or 1080p and optionally enable Microphone, then tap Start recording. Approve the Android screen-capture prompt. The three-second countdown gives you time to leave the app.",
        "Stop a recording" to "Tap Stop recording in the app or use Stop from the floating half-moon control or the recording notification. The completed MP4 then appears in Recordings.",
        "Find your videos" to "Videos are saved locally under Movies/ScreenRecorder and are listed in the Recordings tab after saving.",
        "Download, share, and delete" to "Use Download to copy a video to Download/ScreenRecorder, Share to send it through Android’s share sheet, or Delete to remove it from MediaStore. Check that the destination app accepts MP4 files.",
        "Troubleshooting" to "If recording does not start, approve screen-capture consent and the overlay permission. If microphone audio is missing, enable Microphone and grant RECORD_AUDIO. If a video is not visible immediately, wait for MediaStore indexing and refresh the Recordings tab. Low storage, protected content, or device restrictions can also prevent a complete recording.",
        "More help" to "For the latest EasyTechInfo information, visit https://easytechinfo.net. No support email address is configured in this build."
    )
}

class MainActivity : ComponentActivity() {
    companion object { const val EXTRA_OPEN_RECORDINGS = "openRecordings" }
    private var pendingMic = false
    private var pendingQuality = 720
    private var waitingForOverlayPermission = false
    private var countdown by mutableIntStateOf(0)
    private var running by mutableStateOf(false)
    private var tabRequest by mutableIntStateOf(0)
    private var startedAt by mutableLongStateOf(0L)
    private val stateReceiver = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent?) { running = i?.getBooleanExtra(ScreenRecorderService.EXTRA_RUNNING, false) == true; startedAt = i?.getLongExtra(ScreenRecorderService.EXTRA_STARTED_AT, 0L) ?: 0L } }

    private val captureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, ScreenRecorderService::class.java).apply {
                action = ScreenRecorderService.ACTION_START; putExtra(ScreenRecorderService.EXTRA_RESULT_CODE, result.resultCode); putExtra(ScreenRecorderService.EXTRA_RESULT_DATA, result.data)
                val size = captureSize(pendingQuality)
                putExtra(ScreenRecorderService.EXTRA_WIDTH, size.first); putExtra(ScreenRecorderService.EXTRA_HEIGHT, size.second); putExtra(ScreenRecorderService.EXTRA_MIC, pendingMic)
            }
            countdown = 3
            lifecycleScope.launch {
                repeat(3) { value -> countdown = 3 - value; delay(1000) }
                countdown = 0
                ContextCompat.startForegroundService(this@MainActivity, intent)
            }
        }
    }
    private val micLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted || !pendingMic) requestCapture() }

    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); tabRequest = if (intent.getBooleanExtra(EXTRA_OPEN_RECORDINGS, false)) 1 else 0; registerReceiver(stateReceiver, IntentFilter(ScreenRecorderService.ACTION_STATE), RECEIVER_NOT_EXPORTED); setContent { AppShellBranded() } }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); if (intent.getBooleanExtra(EXTRA_OPEN_RECORDINGS, false)) tabRequest = 1 }
    override fun onResume() { super.onResume(); if (waitingForOverlayPermission && Settings.canDrawOverlays(this)) { waitingForOverlayPermission = false; requestCapture() } }
    override fun onDestroy() { unregisterReceiver(stateReceiver); super.onDestroy() }

    private fun requestCapture() { if (!Settings.canDrawOverlays(this)) { waitingForOverlayPermission = true; startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))); return }; val manager = getSystemService(MediaProjectionManager::class.java); captureLauncher.launch(manager.createScreenCaptureIntent()) }
    private fun beginRecording(quality: Int, microphone: Boolean) { pendingQuality = quality; pendingMic = microphone; if (microphone && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) micLauncher.launch(Manifest.permission.RECORD_AUDIO) else requestCapture() }
    private fun stopRecording() { startService(Intent(this, ScreenRecorderService::class.java).setAction(ScreenRecorderService.ACTION_STOP)) }

    @Composable private fun AppShell() {
        var tab by remember { mutableIntStateOf(0) }
        var showAbout by remember { mutableStateOf(false) }
        var appearance by remember { mutableStateOf("Dark") }
        val dark = appearance == "Dark" || (appearance == "System" && isSystemInDarkTheme())
        val colors = if (dark) darkColorScheme(background = Color(0xFF151515), surface = Color(0xFF202020), surfaceVariant = Color(0xFF262626), primary = Color(0xFFA7D1E8), onPrimary = Color(0xFF151515), error = Color(0xFFFF5148), onBackground = Color(0xFFEEEEEE), onSurface = Color(0xFFEEEEEE), onSurfaceVariant = Color(0xFF9DA3A6)) else lightColorScheme(primary = Color(0xFF456B7D), secondary = Color(0xFF5D6970), error = Color(0xFFB3261E))
        MaterialTheme(colorScheme = colors) { Scaffold(containerColor = MaterialTheme.colorScheme.background, bottomBar = { NavigationBar(containerColor = MaterialTheme.colorScheme.surface) { NavigationBarItem(tab == 0, { tab = 0 }, icon = { Text("⌂") }, label = { Text("Home") }); NavigationBarItem(tab == 1, { tab = 1 }, icon = { Text("▣") }, label = { Text("Recordings") }); NavigationBarItem(tab == 2, { tab = 2 }, icon = { Text("⚙") }, label = { Text("Settings") }) } }) { padding -> Box(Modifier.padding(padding).fillMaxSize()) { when (tab) { 0 -> ModernRecordScreen(); 1 -> ModernRecordingsScreen(); else -> ModernSettingsScreen(appearance) { appearance = it } } } } }
    }

    @Composable private fun AppShellBranded() {
        var tab by remember { mutableIntStateOf(tabRequest) }
        LaunchedEffect(tabRequest) { tab = tabRequest }
        var showAbout by remember { mutableStateOf(false) }
        var infoPage by remember { mutableStateOf<OfflineInfoPage?>(null) }
        var appearance by remember { mutableStateOf("Dark") }
        val dark = appearance == "Dark" || (appearance == "System" && isSystemInDarkTheme())
        val colors = if (dark) darkColorScheme(background = Color(0xFF151515), surface = Color(0xFF202020), surfaceVariant = Color(0xFF262626), primary = Color(0xFFA7D1E8), onPrimary = Color(0xFF151515), error = Color(0xFFFF5148), onBackground = Color(0xFFEEEEEE), onSurface = Color(0xFFEEEEEE), onSurfaceVariant = Color(0xFF9DA3A6)) else lightColorScheme(primary = Color(0xFF456B7D), secondary = Color(0xFF5D6970), error = Color(0xFFB3261E))
        MaterialTheme(colorScheme = colors) {
            Scaffold(containerColor = MaterialTheme.colorScheme.background, bottomBar = { if (!showAbout) NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(tab == 0, { tab = 0 }, icon = { Text("⌂") }, label = { Text("Home") })
                NavigationBarItem(tab == 1, { tab = 1 }, icon = { Text("▣") }, label = { Text("Recordings") })
                NavigationBarItem(tab == 2, { tab = 2 }, icon = { Text("⚙") }, label = { Text("Settings") })
            } }) { padding ->
                Box(Modifier.padding(if (showAbout) PaddingValues(0.dp) else padding).fillMaxSize()) {
                    when { infoPage != null -> OfflineInfoScreen(infoPage!!, { infoPage = null }); showAbout -> AboutAppScreenNative({ showAbout = false }) { infoPage = it }; tab == 0 -> ModernRecordScreen(); tab == 1 -> ModernRecordingsScreen(); else -> ModernSettingsScreen(appearance, { appearance = it }, { showAbout = true }) }
                }
            }
        }
    }

    @Composable private fun RecorderApp() {
        var tab by remember { mutableIntStateOf(0) }
        MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF5E4BA8), secondary = Color(0xFF4D638F), tertiary = Color(0xFF8C4A60))) { Scaffold(bottomBar = { NavigationBar { NavigationBarItem(tab == 0, { tab = 0 }, icon = { Text("●") }, label = { Text("Record") }); NavigationBarItem(tab == 1, { tab = 1 }, icon = { Text("▣") }, label = { Text("Library") }) } }) { padding -> Box(Modifier.padding(padding).fillMaxSize()) { if (tab == 0) ModernRecordScreen() else ModernRecordingsScreen() } } }
    }

    @Composable private fun RecordScreen() {
        var quality by remember { mutableIntStateOf(720) }; var microphone by remember { mutableStateOf(false) }; var showSettings by remember { mutableStateOf(false) }
        val elapsed by produceState(0L, running, startedAt) { while (running) { value = (System.currentTimeMillis() - startedAt) / 1000; delay(1000) } }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(28.dp)); Text("Screen Recorder", style = MaterialTheme.typography.headlineMedium); Spacer(Modifier.height(52.dp))
            Text(if (running) formatDuration(elapsed) else if (countdown > 0) countdown.toString() else "Ready", style = MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(36.dp)); Text(if (running) "Recording your screen" else if (countdown > 0) "Get ready…" else "Capture your screen in MP4", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.weight(1f)); OutlinedButton(onClick = { showSettings = true }, enabled = !running && countdown == 0) { Text("Quality: ${quality}p  •  Mic: ${if (microphone) "On" else "Off"}") }; Spacer(Modifier.height(16.dp))
            Button(onClick = { if (running) stopRecording() else if (countdown == 0) beginRecording(quality, microphone) }, enabled = countdown == 0, modifier = Modifier.fillMaxWidth().height(54.dp)) { Text(if (running) "Stop recording" else "Start recording") }; Spacer(Modifier.height(24.dp))
        }
        if (showSettings) AlertDialog(onDismissRequest = { showSettings = false }, title = { Text("Recording settings") }, text = { Column { Text("Resolution"); Row { FilterChip(quality == 720, { quality = 720 }, { Text("720p") }); Spacer(Modifier.width(8.dp)); FilterChip(quality == 1080, { quality = 1080 }, { Text("1080p") }) }; Spacer(Modifier.height(16.dp)); Row(verticalAlignment = Alignment.CenterVertically) { Text("Microphone", Modifier.weight(1f)); Switch(microphone, { microphone = it }) } } }, confirmButton = { TextButton({ showSettings = false }) { Text("Done") } })
    }

    @Composable private fun RecordingsScreen() {
        var items by remember { mutableStateOf(loadRecordings()) }; LaunchedEffect(Unit) { while (true) { items = loadRecordings(); delay(1500) } }
        Column(Modifier.fillMaxSize().padding(20.dp)) { Text("Recordings", style = MaterialTheme.typography.headlineMedium); Spacer(Modifier.height(16.dp)); if (items.isEmpty()) Box(Modifier.fillMaxSize(), Alignment.Center) { Text("No recordings yet") } else LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) { items(items, key = { it.uri }) { item -> RecordingRow(item) } } }
    }
    @Composable private fun RecordingRow(item: Recording) { Card(Modifier.fillMaxWidth()) { Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(item.name, maxLines = 1); Text("${formatDuration(item.duration / 1000)}  •  ${item.size / 1024 / 1024} MB", style = MaterialTheme.typography.bodySmall) }; TextButton({ startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }) { Text("Play") }; TextButton({ download(item) }) { Text("Download") }; TextButton({ share(item.uri) }) { Text("Share") }; TextButton({ contentResolver.delete(item.uri, null, null) }) { Text("Delete") } } } }
    @Composable private fun ModernRecordScreen() {
        var quality by remember { mutableIntStateOf(720) }; var microphone by remember { mutableStateOf(false) }; var showSettings by remember { mutableStateOf(false) }
        val elapsed by produceState(0L, running, startedAt) { while (running) { value = (System.currentTimeMillis() - startedAt) / 1000; delay(1000) } }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("Screen Recorder", style = MaterialTheme.typography.headlineSmall); Text("Simple, private screen capture", color = MaterialTheme.colorScheme.onSurfaceVariant) }; AssistChip(onClick = { showSettings = true }, enabled = !running && countdown == 0, label = { Text("Settings") }) }
            Spacer(Modifier.height(20.dp)); Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = if (running) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) { Column(Modifier.padding(20.dp)) { Text(if (running) "Recording now" else if (countdown > 0) "Get ready" else "Ready to record", style = MaterialTheme.typography.titleLarge); Text(if (running) "Your screen is being captured" else if (countdown > 0) "Starting in a moment" else "Press Start when you are ready", color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.height(20.dp)); Text(if (running) formatDuration(elapsed) else if (countdown > 0) countdown.toString() else "Ready", style = if (running) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineMedium, color = if (running) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface); Text(if (running) "Recording duration" else if (countdown > 0) "Recording will begin automatically" else "MP4 • 30 FPS", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) } }
            Spacer(Modifier.height(20.dp)); Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) { AssistChip(onClick = { showSettings = true }, enabled = !running && countdown == 0, label = { Text("${quality}p · 30 FPS") }); AssistChip(onClick = { showSettings = true }, enabled = !running && countdown == 0, label = { Text(if (microphone) "Mic on" else "Mic off") }) }
            Spacer(Modifier.height(24.dp)); Button(onClick = { if (running) stopRecording() else if (countdown == 0) beginRecording(quality, microphone) }, enabled = countdown == 0, modifier = Modifier.fillMaxWidth().height(56.dp), shape = MaterialTheme.shapes.large) { Text(if (running) "Stop recording" else "Start recording", style = MaterialTheme.typography.titleMedium) }; Spacer(Modifier.height(12.dp)); Text(if (running) "Stop from the floating control anytime" else "No account or internet connection required", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (showSettings) AlertDialog(onDismissRequest = { showSettings = false }, title = { Text("Recording settings") }, text = { Column { Text("Resolution"); Row { FilterChip(quality == 720, { quality = 720 }, { Text("720p") }); Spacer(Modifier.width(8.dp)); FilterChip(quality == 1080, { quality = 1080 }, { Text("1080p") }) }; Spacer(Modifier.height(16.dp)); Row(verticalAlignment = Alignment.CenterVertically) { Text("Microphone", Modifier.weight(1f)); Switch(microphone, { microphone = it }) } } }, confirmButton = { TextButton({ showSettings = false }) { Text("Done") } })
    }

    @Composable private fun ModernRecordingsScreen() {
        var items by remember { mutableStateOf(loadRecordings()) }
        var visibleCount by remember { mutableIntStateOf(10) }
        val listState = rememberLazyListState()
        LaunchedEffect(Unit) { while (true) { items = loadRecordings(); delay(1500) } }
        LaunchedEffect(items.size) { visibleCount = minOf(10, items.size) }
        LaunchedEffect(listState, items.size) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { lastIndex ->
                if (lastIndex >= visibleCount - 2 && visibleCount < items.size) visibleCount = minOf(visibleCount + 10, items.size)
            }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("Your library", style = MaterialTheme.typography.headlineSmall); Text("Saved in Movies/ScreenRecorder", color = MaterialTheme.colorScheme.onSurfaceVariant) }; Text("${items.size}", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary) }
            Spacer(Modifier.height(16.dp))
            if (items.isEmpty()) {
                Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) { Text("No recordings yet", style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(6.dp)); Text("Start a recording and it will appear here.", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            } else {
                LazyColumn(Modifier.weight(1f), state = listState, verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 12.dp)) { items(items.take(visibleCount), key = { it.uri }) { item -> ModernRecordingRow(item) } }
            }
        }
    }

    @Composable private fun ModernRecordingRow(item: Recording) {
        ModernRecordingRowWithIcons(item)
    }

    private enum class LibraryIcon { PLAY, DOWNLOAD, SHARE, DELETE }

    @Composable private fun ModernRecordingRowWithIcons(item: Recording) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(item.name, maxLines = 1, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text("${formatDuration(item.duration / 1000)}  ·  ${formatSize(item.size)}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LibraryAction(LibraryIcon.PLAY, "Play", Modifier.weight(1f)) { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                    LibraryAction(LibraryIcon.DOWNLOAD, "Download", Modifier.weight(1f)) { download(item) }
                    LibraryAction(LibraryIcon.SHARE, "Share", Modifier.weight(1f)) { share(item.uri) }
                    LibraryAction(LibraryIcon.DELETE, "Delete", Modifier.weight(1f)) { contentResolver.delete(item.uri, null, null) }
                }
            }
        }
    }

    @Composable private fun LibraryAction(icon: LibraryIcon, label: String, modifier: Modifier, onClick: () -> Unit) {
        OutlinedButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 2.dp, vertical = 5.dp), modifier = modifier) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                LibraryGlyph(icon)
                Spacer(Modifier.height(2.dp))
                Text(label, maxLines = 1, style = MaterialTheme.typography.labelSmall)
            }
        }
    }

    @Composable private fun LibraryGlyph(icon: LibraryIcon) {
        val color = if (icon == LibraryIcon.DELETE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        Canvas(Modifier.size(18.dp)) {
            val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
            fun p(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x.dp.toPx(), y.dp.toPx())
            when (icon) {
                LibraryIcon.PLAY -> drawPath(Path().apply { moveTo(5.dp.toPx(), 3.dp.toPx()); lineTo(14.dp.toPx(), 9.dp.toPx()); lineTo(5.dp.toPx(), 15.dp.toPx()); close() }, color, style = stroke)
                LibraryIcon.DOWNLOAD -> { drawLine(color, p(9f, 2f), p(9f, 11f), stroke.width, StrokeCap.Round); drawLine(color, p(5f, 8f), p(9f, 12f), stroke.width, StrokeCap.Round); drawLine(color, p(13f, 8f), p(9f, 12f), stroke.width, StrokeCap.Round); drawLine(color, p(4f, 16f), p(14f, 16f), stroke.width, StrokeCap.Round) }
                LibraryIcon.SHARE -> { drawLine(color, p(6f, 9f), p(12f, 5f), stroke.width, StrokeCap.Round); drawLine(color, p(6f, 10f), p(12f, 14f), stroke.width, StrokeCap.Round); drawCircle(color, 2.dp.toPx(), p(4f, 10f), style = stroke); drawCircle(color, 2.dp.toPx(), p(14f, 4f), style = stroke); drawCircle(color, 2.dp.toPx(), p(14f, 15f), style = stroke) }
                LibraryIcon.DELETE -> { drawRoundRect(color, topLeft = p(4f, 5f), size = androidx.compose.ui.geometry.Size(10.dp.toPx(), 11.dp.toPx()), cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.dp.toPx()), style = stroke); drawLine(color, p(3f, 4f), p(15f, 4f), stroke.width, StrokeCap.Round); drawLine(color, p(7f, 2f), p(11f, 2f), stroke.width, StrokeCap.Round) }
            }
        }
    }

    @Composable private fun ModernSettingsScreen(appearance: String, onAppearanceChange: (String) -> Unit) { ModernSettingsScreen(appearance, onAppearanceChange, {}) }

    @Composable private fun ModernSettingsScreen(appearance: String, onAppearanceChange: (String) -> Unit, onAbout: () -> Unit) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text("Settings", style = MaterialTheme.typography.headlineSmall); Text("Personalize your recorder", color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.height(24.dp))
            Text("Appearance", style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(8.dp)); Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) { Text("Choose how Screen Recorder looks", color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.height(12.dp)); Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("System", "Light", "Dark").forEach { mode -> FilterChip(selected = appearance == mode, onClick = { onAppearanceChange(mode) }, label = { Text(mode) }) } } } }
            Spacer(Modifier.height(20.dp)); Text("Recording", style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(8.dp)); Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) { Text("Videos are saved automatically", style = MaterialTheme.typography.bodyLarge); Spacer(Modifier.height(4.dp)); Text("Movies/ScreenRecorder", color = MaterialTheme.colorScheme.onSurfaceVariant); HorizontalDivider(Modifier.padding(vertical = 14.dp)); Text("Use the floating control to stop without opening the recorder over your capture.", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            Spacer(Modifier.height(20.dp)); Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) { Column(Modifier.padding(16.dp)) { Text("Privacy first", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer); Spacer(Modifier.height(4.dp)); Text("Recordings stay on this device. No account or internet connection is required.", color = MaterialTheme.colorScheme.onErrorContainer) } }
            Spacer(Modifier.height(20.dp)); Card(Modifier.fillMaxWidth().clickable { onAbout() }) { Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) { Text("◎", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge); Spacer(Modifier.width(14.dp)); Column(Modifier.weight(1f)) { Text("About App", style = MaterialTheme.typography.titleMedium); Text("easytechinfo.net", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }; Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleLarge) } }
        }
    }

    @Composable private fun AboutAppScreenNative(onBack: () -> Unit, onOpenPage: (OfflineInfoPage) -> Unit) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { TextButton(onClick = onBack) { Text("‹  Back") }; Text("About App", style = MaterialTheme.typography.titleLarge) }
            Spacer(Modifier.height(20.dp)); Card(Modifier.fillMaxWidth()) { Column {
                AboutRow("◎", "easytechinfo.net") { openExternalUrl(ExternalLinks.WEBSITE) }
                AboutRow("✓", "Privacy Policy") { onOpenPage(OfflineInfoPage.PRIVACY) }
                AboutRow("▤", "Terms of Use") { onOpenPage(OfflineInfoPage.TERMS) }
                AboutRow("✉", "Help & Feedback") { onOpenPage(OfflineInfoPage.HELP) }
            } }
        }
    }

    @Composable private fun OfflineInfoScreen(page: OfflineInfoPage, onBack: () -> Unit) {
        val title = when (page) { OfflineInfoPage.PRIVACY -> "Privacy Policy"; OfflineInfoPage.TERMS -> "Terms of Use"; OfflineInfoPage.HELP -> "Help & Feedback" }
        val content = when (page) { OfflineInfoPage.PRIVACY -> OfflineContent.PRIVACY; OfflineInfoPage.TERMS -> OfflineContent.TERMS; OfflineInfoPage.HELP -> OfflineContent.HELP }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { TextButton(onClick = onBack) { Text("‹  Back") }; Text(title, style = MaterialTheme.typography.titleLarge) }
            Spacer(Modifier.height(16.dp)); Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(20.dp)) {
                if (page == OfflineInfoPage.PRIVACY) { Text(OfflineContent.PRIVACY_EFFECTIVE_DATE, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge); Spacer(Modifier.height(16.dp)) }
                content.forEach { item -> if (item is Pair<*, *>) { Text(item.first.toString(), style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(6.dp)); Text(item.second.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge); Spacer(Modifier.height(18.dp)) } else { Text(item.toString(), style = MaterialTheme.typography.bodyLarge); Spacer(Modifier.height(18.dp)) } }
            } }
            if (page == OfflineInfoPage.HELP) { Spacer(Modifier.height(16.dp)); TextButton(onClick = { openExternalUrl(ExternalLinks.WEBSITE) }) { Text("Open easytechinfo.net") } }
        }
    }

    @Composable private fun AboutAppScreen(onBack: () -> Unit, onOpenPage: (OfflineInfoPage) -> Unit) {
        val version = remember { runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "1.0" }
        var licensesVisible by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { TextButton(onClick = onBack) { Text("‹  Back") }; Text("About App", style = MaterialTheme.typography.titleLarge) }
            Spacer(Modifier.height(22.dp))
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = MaterialTheme.shapes.large) { Image(painterResource(com.example.screenrecorder.R.drawable.ic_easy_screen_recorder), "Easy Screen Recorder icon", Modifier.size(88.dp).padding(12.dp)) }
                Spacer(Modifier.height(14.dp)); Text("Easy Screen Recorder", style = MaterialTheme.typography.titleLarge); Text("Version $version", color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.height(8.dp)); Text("Developed by EasyTechInfo", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(6.dp)); Text("Made with ❤️ in India", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(24.dp)); Card(Modifier.fillMaxWidth()) { Column {
                AboutRow("◎", "easytechinfo.net") { openExternalUrl(ExternalLinks.WEBSITE) }
                AboutRow("✓", "Privacy Policy") { openExternalUrl(ExternalLinks.PRIVACY_POLICY) }
                AboutRow("▤", "Terms of Use") { openExternalUrl(ExternalLinks.TERMS_OF_USE) }
                AboutRow("✉", "Help & Feedback") { openExternalUrl(ExternalLinks.HELP_FEEDBACK) }
                AboutRow("★", "Rate App") { rateApp() }
                AboutRow("↗", "Share App") { shareApp() }
                AboutRow("ⓘ", "Open Source Licenses") { licensesVisible = true }
            } }
            Spacer(Modifier.height(28.dp)); Text("© 2026 EasyTechInfo. All rights reserved.", Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center); Spacer(Modifier.height(18.dp))
        }
        if (licensesVisible) AlertDialog(onDismissRequest = { licensesVisible = false }, title = { Text("Open Source Licenses") }, text = { Text("Easy Screen Recorder uses AndroidX Core, Activity Compose, Jetpack Compose UI, Material 3 and Lifecycle Runtime Compose. These libraries are distributed under their respective open-source licenses.") }, confirmButton = { TextButton({ licensesVisible = false }) { Text("Close") } })
    }

    @Composable private fun AboutRow(symbol: String, label: String, onClick: () -> Unit) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 17.dp), verticalAlignment = Alignment.CenterVertically) { Text(symbol, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(28.dp)); Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge); Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleLarge) }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }

    private fun openExternalUrl(url: String?) {
        if (url == null) { Toast.makeText(this, "This link is not configured yet.", Toast.LENGTH_SHORT).show(); return }
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { Toast.makeText(this, "Unable to open link.", Toast.LENGTH_SHORT).show() }
    }

    private fun rateApp() {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
        runCatching { startActivity(market) }.onFailure { openExternalUrl("https://play.google.com/store/apps/details?id=$packageName") }
    }

    private fun shareApp() {
        val text = "Try Easy Screen Recorder: https://play.google.com/store/apps/details?id=$packageName"
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share app"))
    }

    private fun formatSize(bytes: Long): String = if (bytes < 1024 * 1024) "${maxOf(1, bytes / 1024)} KB" else "${bytes / 1024 / 1024} MB"

    private fun share(uri: Uri) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("Easy Screen Recorder video", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "Share recording"))
    }
    private fun download(item: Recording) { Thread { try { val values = android.content.ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, item.name); put(MediaStore.Downloads.MIME_TYPE, "video/mp4"); put(MediaStore.Downloads.RELATIVE_PATH, "Download/ScreenRecorder"); put(MediaStore.Downloads.IS_PENDING, 1) }; val uri = contentResolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: error("Could not create download"); contentResolver.openInputStream(item.uri).use { input -> contentResolver.openOutputStream(uri).use { output -> requireNotNull(input); requireNotNull(output); input.copyTo(output) } }; contentResolver.update(uri, android.content.ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null); runOnUiThread { Toast.makeText(this, "Video downloaded successfully\nSaved in Download/ScreenRecorder", Toast.LENGTH_LONG).show() } } catch (_: Exception) { runOnUiThread { Toast.makeText(this, "Could not download video\nPlease try again", Toast.LENGTH_LONG).show() } } }.start() }
    private fun captureSize(quality: Int): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        val display = windowManager.defaultDisplay
        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)
        val nativeWidth = metrics.widthPixels
        val nativeHeight = metrics.heightPixels
        val portrait = nativeHeight >= nativeWidth
        val nativeShort = minOf(nativeWidth, nativeHeight)
        val nativeLong = maxOf(nativeWidth, nativeHeight)
        val requestedShort = if (quality == 1080) 1080 else 720
        // Preserve the real display aspect ratio. Never upscale a lower-resolution panel.
        val scale = minOf(1f, requestedShort.toFloat() / nativeShort.toFloat())
        val short = (nativeShort * scale).toInt().coerceAtLeast(2).let { if (it % 2 == 0) it else it - 1 }
        val long = (nativeLong * scale).toInt().coerceAtLeast(2).let { if (it % 2 == 0) it else it - 1 }
        return if (portrait) short to long else long to short
    }
    private fun loadRecordings(): List<Recording> { val result = mutableListOf<Recording>(); val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY); val projection = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.RELATIVE_PATH, MediaStore.Video.Media.DURATION, MediaStore.Video.Media.SIZE); contentResolver.query(collection, projection, null, null, "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { c -> val id = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID); val path = c.getColumnIndexOrThrow(MediaStore.Video.Media.RELATIVE_PATH); while (c.moveToNext()) { val relativePath = c.getString(path)?.trimEnd('/'); if (relativePath == "Movies/ScreenRecorder") result += Recording(ContentUris.withAppendedId(collection, c.getLong(id)), c.getString(c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)), c.getLong(c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)), c.getLong(c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE))) } }; return result }
    private fun formatDuration(seconds: Long) = String.format(Locale.US, "%02d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60)
}
