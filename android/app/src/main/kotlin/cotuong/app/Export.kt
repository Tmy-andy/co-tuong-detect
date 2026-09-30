package cotuong.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.animation.core.FastOutSlowInEasing
import cotuong.core.MoveTracker
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Renders the replay timeline to an H.264 MP4 and saves it to Movies/CoTuong
object ReplayExport {
    private const val MIME = "video/avc"
    private const val W = 720
    private const val BOARD_H = 792
    private const val H = 880
    private const val FPS = 30

    // Content Uri of the last saved video (Android 10+), for opening it in a player
    var lastUri: android.net.Uri? = null; private set

    fun run(context: Context, timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>, speed: Float, onProgress: (Float) -> Unit): String {
        val labels = replayLabels(timeline, moves)
        val plan = ArrayList<Pair<Int, Float>>()
        fun frames(ms: Int) = maxOf(1, Math.round(ms * FPS / 1000f))
        timeline.forEachIndexed { i, s ->
            val m = moves.getOrNull(s.move)?.move
            if (m != null) {
                val n = frames(moveMillis(m, speed))
                for (k in 1..n) plan += i to FastOutSlowInEasing.transform(k.toFloat() / n)
            }
            repeat(frames(holdMillis(m != null, speed))) { plan += i to 1f }
        }
        repeat(2 * FPS) { plan += timeline.lastIndex to 1f }

        val tmp = File(context.cacheDir, "replay_export.mp4")
        val renderer = BoardRenderer(android.graphics.BitmapFactory.decodeResource(context.resources, R.drawable.wood_grain))
        val bar = android.graphics.Paint().apply { color = 0xFF5B3A1A.toInt() }
        encode(tmp, plan.size, onProgress) { n, _, canvas ->
            val (i, p) = plan[n]
            val s = timeline[i]
            renderer.draw(canvas, W.toFloat(), s.state, moves.getOrNull(s.move)?.move, timeline.getOrNull(i - 1)?.state, p)
            canvas.drawRect(0f, BOARD_H.toFloat(), W.toFloat(), H.toFloat(), bar)
            renderer.label(canvas, labels[i].full, W / 2f, (BOARD_H + H) / 2f, 40f, 0xFFFFFFFF.toInt(), true)
            n == 0 || plan[n - 1] != plan[n]
        }
        return save(context, tmp)
    }

    // render(n, bitmap, canvas) draws frame n and returns false when it equals the previous frame
    private fun encode(out: File, frames: Int, onProgress: (Float) -> Unit, render: (Int, Bitmap, Canvas) -> Boolean) {
        val fmt = MediaFormat.createVideoFormat(MIME, W, H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 2_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MIME)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        val info = MediaCodec.BufferInfo()
        fun drain(end: Boolean) {
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) { if (end) continue else return }
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = muxer.addTrack(codec.outputFormat); muxer.start(); continue }
                if (idx < 0) continue
                val buf = codec.getOutputBuffer(idx)!!
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (info.size > 0 && track >= 0) {
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    muxer.writeSampleData(track, buf, info)
                }
                codec.releaseOutputBuffer(idx, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        }
        fun nextInput(): Int {
            while (true) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) return i
                drain(false)
            }
        }
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val argb = IntArray(W * H)
        val y = ByteArray(W * H); val u = ByteArray(W * H / 4); val v = ByteArray(W * H / 4)
        try {
            for (n in 0 until frames) {
                if (render(n, bmp, canvas)) {
                    bmp.getPixels(argb, 0, W, 0, 0, W, H)
                    toI420(argb, y, u, v)
                }
                val idx = nextInput()
                val img = codec.getInputImage(idx)!!
                writePlane(img.planes[0], y, W, H)
                writePlane(img.planes[1], u, W / 2, H / 2)
                writePlane(img.planes[2], v, W / 2, H / 2)
                codec.queueInputBuffer(idx, 0, W * H * 3 / 2, n * 1_000_000L / FPS, 0)
                drain(false)
                if (n % 15 == 0) onProgress(n.toFloat() / frames)
            }
            codec.queueInputBuffer(nextInput(), 0, 0, frames * 1_000_000L / FPS, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
        } finally {
            codec.stop(); codec.release()
            if (track >= 0) muxer.stop()
            muxer.release()
            bmp.recycle()
        }
    }

    // BT.601 limited-range RGB -> I420, chroma from the top-left pixel of each 2x2 block
    private fun toI420(argb: IntArray, y: ByteArray, u: ByteArray, v: ByteArray) {
        for (j in 0 until H) for (i in 0 until W) {
            val c = argb[j * W + i]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            y[j * W + i] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
            if (j and 1 == 0 && i and 1 == 0) {
                val k = (j / 2) * (W / 2) + i / 2
                u[k] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte()
                v[k] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte()
            }
        }
    }

    private fun writePlane(plane: Image.Plane, data: ByteArray, w: Int, h: Int) {
        val buf = plane.buffer
        val rs = plane.rowStride; val ps = plane.pixelStride
        for (row in 0 until h) {
            if (ps == 1) { buf.position(row * rs); buf.put(data, row * w, w) }
            else for (col in 0 until w) buf.put(row * rs + col * ps, data[row * w + col])
        }
    }

    private fun save(context: Context, tmp: File): String {
        val name = "cotuong_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/CoTuong")
                }
                val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
                context.contentResolver.openOutputStream(uri)!!.use { os -> tmp.inputStream().use { it.copyTo(os) } }
                lastUri = uri
                return "Movies/CoTuong/$name"
            }
            lastUri = null
            val f = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), name)
            tmp.copyTo(f, overwrite = true)
            return f.path
        } finally {
            tmp.delete()
        }
    }
}
