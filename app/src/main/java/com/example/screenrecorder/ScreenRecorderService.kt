package com.example.screenrecorder

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.os.Environment
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.LinearLayout
import android.util.Log
import java.io.File
import java.io.FileInputStream
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class ScreenRecorderService : Service() {
    private var projection: MediaProjection? = null
    private var recorder: MediaRecorder? = null
    private var outputUri: Uri? = null
    private var tempFile: File? = null
    private var startedAt = 0L
    private var isRecording = false
    private var stopping = false
    private var virtualDisplay: VirtualDisplay? = null
    private val projectionCallback = object : MediaProjection.Callback() { override fun onStop() { if (isRecording && !stopping) stopRecording() } }
    private var windowManager: WindowManager? = null
    private var bubble: View? = null
    private var popup: View? = null

    override fun onCreate() { super.onCreate(); createChannel() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!isRecording) startRecording(intent)
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(intent: Intent) {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA) ?: return stopSelf()
        val width = intent.getIntExtra(EXTRA_WIDTH, 1280)
        val height = intent.getIntExtra(EXTRA_HEIGHT, 720)
        val microphone = intent.getBooleanExtra(EXTRA_MIC, false)
        startForeground(NOTIFICATION_ID, notification("Preparing recording…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            projection = manager.getMediaProjection(resultCode, data)
            projection?.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
            val name = "Recording_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())}.mp4"
            tempFile = File(cacheDir, name)
            recorder = MediaRecorder().apply {
                if (microphone) setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                if (microphone) { setAudioEncoder(MediaRecorder.AudioEncoder.AAC); setAudioEncodingBitRate(128000); setAudioSamplingRate(44100) }
                setVideoEncoder(MediaRecorder.VideoEncoder.H264); setVideoEncodingBitRate(if (maxOf(width, height) >= 1920) 8_000_000 else 5_000_000)
                setVideoFrameRate(30); setVideoSize(width, height); setOutputFile(tempFile!!.absolutePath); prepare()
            }
            val surface = recorder!!.surface
            virtualDisplay = projection!!.createVirtualDisplay("ScreenRecorder", width, height, resources.displayMetrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)
            recorder!!.start(); startedAt = System.currentTimeMillis(); isRecording = true; showBubble(); broadcastState()
            updateNotification()
        } catch (e: Exception) { Log.e("ScreenRecorder", "Could not start recording", e); outputUri?.let { contentResolver.delete(it, null, null) }; tempFile?.delete(); projection?.stop(); stopSelf() }
    }

    private fun stopRecording() {
        if (!isRecording || stopping) { if (!isRecording) stopSelf(); return }
        Log.i("ScreenRecorder", "Stop requested"); stopping = true
        Thread { finishRecording() }.start()
    }

    private fun finishRecording() {
        var finalized = false
        try {
            Log.i("ScreenRecorder", "Finalization started; stopping MediaRecorder")
            recorder?.stop()
            finalized = true
            Log.i("ScreenRecorder", "MediaRecorder stopped")
        } catch (e: RuntimeException) {
            Log.e("ScreenRecorder", "MediaRecorder.stop() failed", e)
            outputUri?.let { contentResolver.delete(it, null, null) }
        } finally {
            recorder?.reset(); recorder?.release(); recorder = null
            virtualDisplay?.release(); virtualDisplay = null
            projection?.unregisterCallback(projectionCallback); projection?.stop(); projection = null
            if (finalized) publishRecording()
            else tempFile?.delete()
            isRecording = false; stopping = false; removeBubble(); broadcastState()
            stopForeground(STOP_FOREGROUND_REMOVE)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            stopSelf()
        }
    }

    private fun publishRecording() {
        val source = tempFile ?: return
        try {
            val values = ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, source.name); put(MediaStore.Video.Media.MIME_TYPE, "video/mp4"); put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ScreenRecorder"); put(MediaStore.Video.Media.IS_PENDING, 1) }
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = contentResolver.insert(collection, values) ?: error("MediaStore insert failed")
            outputUri = uri
            FileInputStream(source).use { input -> contentResolver.openOutputStream(uri, "w").use { output -> requireNotNull(output); input.copyTo(output) } }
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            MediaScannerConnection.scanFile(this, arrayOf(File(Environment.getExternalStorageDirectory(), "Movies/ScreenRecorder/${source.name}").absolutePath), arrayOf("video/mp4"), null)
        } catch (e: Exception) {
            Log.e("ScreenRecorder", "Could not publish recording", e); outputUri?.let { contentResolver.delete(it, null, null) }
        } finally { source.delete(); tempFile = null }
    }

    private fun showBubble() { if (!android.provider.Settings.canDrawOverlays(this) || bubble != null) return; windowManager = getSystemService(WindowManager::class.java); val view = TextView(this).apply { text = "●"; textSize = 24f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(190, 35, 45)) }; setOnClickListener { togglePopup() } }; val params = WindowManager.LayoutParams(58, 58, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, android.graphics.PixelFormat.TRANSLUCENT).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END; x = 10 }; try { windowManager?.addView(view, params); bubble = view } catch (_: Exception) { } }
    private fun togglePopup() { if (popup != null) { removePopup(); return }; val panel = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(8, 8, 8, 8); background = GradientDrawable().apply { cornerRadii = floatArrayOf(42f, 42f, 0f, 0f, 0f, 0f, 42f, 42f); setColor(Color.rgb(45, 45, 50)) }; elevation = 12f }; val stop = TextView(this).apply { text = "Stop"; contentDescription = "Stop recording"; textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(190, 35, 45)) }; layoutParams = LinearLayout.LayoutParams(70, 70).apply { rightMargin = 10 }; setOnClickListener { removePopup(); stopRecording() } }; val open = TextView(this).apply { text = "Open"; contentDescription = "Open recorder app"; textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(70, 85, 170)) }; layoutParams = LinearLayout.LayoutParams(70, 70); setOnClickListener { removePopup(); startActivity(Intent(this@ScreenRecorderService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) } }; panel.addView(stop); panel.addView(open); val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, android.graphics.PixelFormat.TRANSLUCENT).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END; x = 0 }; try { windowManager?.addView(panel, params); popup = panel } catch (_: Exception) { } }
    private fun removePopup() { popup?.let { try { windowManager?.removeView(it) } catch (_: Exception) { } }; popup = null }
    private fun removeBubble() { removePopup(); bubble?.let { try { windowManager?.removeView(it) } catch (_: Exception) { } }; bubble = null }

    private fun broadcastState() = sendBroadcast(Intent(ACTION_STATE).setPackage(packageName).putExtra(EXTRA_RUNNING, isRecording).putExtra(EXTRA_STARTED_AT, startedAt))
    private fun notification(text: String): Notification = NotificationCompat.Builder(this, CHANNEL_ID).setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("Screen Recorder").setContentText(text).setOngoing(isRecording).setCategory(NotificationCompat.CATEGORY_SERVICE).addAction(NotificationCompat.Action.Builder(android.R.drawable.ic_media_pause, "Stop", PendingIntent.getService(this, 2, Intent(this, javaClass).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()).build()
    private fun updateNotification() { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification("Recording screen")) }
    private fun createChannel() { getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL_ID, "Screen recording", NotificationManager.IMPORTANCE_LOW)) }
    override fun onBind(intent: Intent?) = null
    override fun onDestroy() { removeBubble(); super.onDestroy() }

    companion object {
        const val ACTION_START = "com.example.screenrecorder.START"; const val ACTION_STOP = "com.example.screenrecorder.STOP"; const val ACTION_STATE = "com.example.screenrecorder.STATE"
        const val EXTRA_RESULT_CODE = "resultCode"; const val EXTRA_RESULT_DATA = "resultData"; const val EXTRA_WIDTH = "width"; const val EXTRA_HEIGHT = "height"; const val EXTRA_MIC = "microphone"; const val EXTRA_RUNNING = "running"; const val EXTRA_STARTED_AT = "startedAt"
        private const val CHANNEL_ID = "recording"; private const val NOTIFICATION_ID = 42
    }
}
