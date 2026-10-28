package cotuong.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

// Foreground service for an ohvui replay: records the screen (when allowed), hands the request to the accessibility service, shows progress
class RecordService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var tmp: File? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { AutoPlay.cancel(); return START_NOT_STICKY }
        val req = AutoPlay.pending ?: run { stopSelf(); return START_NOT_STICKY }
        AutoPlay.pending = null
        val data = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(DATA, Intent::class.java) else @Suppress("DEPRECATION") intent?.getParcelableExtra(DATA)
        val code = intent?.getIntExtra(CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val n = build(this, "Đang chuẩn bị…", 0, req.moves.size)
        val grant = data?.takeIf { code == Activity.RESULT_OK }
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, if (grant != null) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, n)
        if (grant != null) startRecording(code, grant)
        val svc = AutoPlayService.instance
        if (svc == null) { end("Chưa bật quyền Trợ năng cho Cờ Tướng"); return START_NOT_STICKY }
        scope.launch { AutoPlay.status.collectLatest { s -> if (s.running) manager(this@RecordService).notify(ID, build(this@RecordService, s.text, s.done, s.total)) } }
        svc.play(req) { err -> end(err) }
        return START_NOT_STICKY
    }

    private fun startRecording(code: Int, data: Intent) {
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val p = mpm.getMediaProjection(code, data) ?: return
            projection = p
            p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { Log.i("cotuong", "projection stopped") } }, Handler(Looper.getMainLooper()))
            val bounds = if (Build.VERSION.SDK_INT >= 30) getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds.let { it.width() to it.height() }
                else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealMetrics(it) }.let { it.widthPixels to it.heightPixels }
            // Hardware H.264 encoders get the screen up to 1080 px wide; software-only ones (emulators) 540 px to keep the frame rate; sizes kept even
            val enc = avcEncoders()
            val cap = if (enc.any { hardware(it) }) 1080 else 540
            fun hOf(w: Int) = (bounds.second.toLong() * w / bounds.first).toInt() and 1.inv()
            val w = listOf(1080, 720, 540).filter { it <= cap }.map { minOf(it, bounds.first) and 1.inv() }
                .firstOrNull { w -> enc.any { it.getCapabilitiesForType("video/avc").videoCapabilities?.isSizeSupported(w, hOf(w)) == true } }
                ?: (minOf(540, bounds.first) and 1.inv())
            val h = hOf(w)
            val f = File(cacheDir, "ohvui_${System.currentTimeMillis()}.mp4"); tmp = f
            val r = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()).apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(w, h); setVideoFrameRate(30); setVideoEncodingBitRate((w.toLong() * h * 4).coerceIn(6_000_000, 12_000_000).toInt())
                setOutputFile(f.absolutePath)
                prepare()
            }
            Log.i("cotuong", "record ${w}x$h encoders=${enc.joinToString { it.name + if (hardware(it)) "(hw)" else "" }}")
            recorder = r
            display = p.createVirtualDisplay("cotuong-rec", w, h, resources.displayMetrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
            r.start()
        } catch (e: Exception) {
            Log.e("cotuong", "record start", e)
            releaseRecording(); tmp?.delete(); tmp = null
        }
    }

    private fun avcEncoders() = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { c -> c.isEncoder && c.supportedTypes.any { it.equals("video/avc", true) } }

    private fun hardware(c: android.media.MediaCodecInfo) = if (Build.VERSION.SDK_INT >= 29) c.isHardwareAccelerated
        else !c.name.startsWith("OMX.google.") && !c.name.startsWith("c2.android.")

    private fun releaseRecording() {
        try { recorder?.stop() } catch (e: Exception) { Log.w("cotuong", "record stop: ${e.message}"); tmp?.delete(); tmp = null }
        recorder?.release(); recorder = null
        display?.release(); display = null
        projection?.stop(); projection = null
    }

    // Finishes the recording, publishes the result and brings the app back
    private fun end(err: String?) {
        releaseRecording()
        val f = tmp?.takeIf { it.exists() && it.length() > 0 }
        val name = f?.let { try { ReplayExport.save(this, it) } catch (e: Exception) { Log.e("cotuong", "record save", e); null } }
        val done = AutoPlay.status.value.done
        AutoPlay.status.value = AutoPlay.Status(running = false, finished = true, error = err, done = if (err == null) AutoPlay.status.value.total else done,
            total = AutoPlay.status.value.total, text = err ?: "Đã đi xong", video = if (name != null) ReplayExport.lastUri else null, videoName = name)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { scope.cancel(); releaseRecording(); super.onDestroy() }

    companion object {
        private const val ID = 3
        private const val CHANNEL = "autoplay"
        private const val CODE = "code"
        private const val DATA = "data"
        private const val STOP = "stop"

        // Starts a replay; data is the screen-capture grant, null to replay without recording
        fun start(c: Context, req: AutoPlay.Request, code: Int, data: Intent?) {
            AutoPlay.pending = req
            c.startForegroundService(Intent(c, RecordService::class.java).putExtra(CODE, code).apply { if (data != null) putExtra(DATA, data) })
        }

        private fun manager(c: Context) = (c.getSystemService(NOTIFICATION_SERVICE) as NotificationManager).also {
            it.createNotificationChannel(NotificationChannel(CHANNEL, "Đi lại trên app Cờ Tướng", NotificationManager.IMPORTANCE_LOW))
        }

        private fun build(c: Context, text: String, done: Int, total: Int): Notification {
            manager(c)
            val stop = PendingIntent.getService(c, 1, Intent(c, RecordService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
            return Notification.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Cờ Tướng: đang đi lại ván")
                .setContentText(text)
                .setProgress(maxOf(1, total), done, false)
                .setOngoing(true).setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null, "Dừng", stop).build())
                .build()
        }
    }
}
