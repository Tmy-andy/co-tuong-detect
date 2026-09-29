package cotuong.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

// Fetch video-only mp4 stream from a YouTube link into cache using NewPipeExtractor
object YouTube {
    private val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    private const val PARALLEL = 4

    private val downloader = object : Downloader() {
        override fun execute(request: org.schabi.newpipe.extractor.downloader.Request): Response {
            val body = request.dataToSend()?.toRequestBody()
            val b = Request.Builder().url(request.url()).method(request.httpMethod(), body).addHeader("User-Agent", UA)
            for ((k, vs) in request.headers()) { b.removeHeader(k); for (v in vs) b.addHeader(k, v) }
            client.newCall(b.build()).execute().use { resp ->
                if (resp.code == 429) throw ReCaptchaException("reCaptcha", request.url())
                return Response(resp.code, resp.message, resp.headers.toMultimap(), resp.body?.string(), resp.request.url.toString())
            }
        }
    }

    @Volatile private var inited = false
    private fun init() { if (!inited) { NewPipe.init(downloader); inited = true } }

    fun videoId(url: String): String = Regex("(?:v=|/shorts/|youtu\\.be/)([A-Za-z0-9_-]{11})").find(url)?.groupValues?.get(1)
        ?: url.trim().takeLast(11)

    data class Fetched(val file: File, val title: String, val width: Int, val height: Int)

    fun fetch(context: Context, url: String, maxHeight: Int = 480, progress: (String) -> Unit): Fetched {
        init()
        val id = videoId(url)
        progress("Lấy thông tin video…")
        val info = StreamInfo.getInfo("https://www.youtube.com/watch?v=$id")
        // Quality is the shorter side, so portrait Shorts get 480x854 rather than 240x426
        fun short(s: org.schabi.newpipe.extractor.stream.VideoStream) = if (s.width > 0 && s.height > 0) minOf(s.width, s.height) else s.height
        val stream = info.videoOnlyStreams.filter { it.format?.suffix == "mp4" && short(it) in 1..maxHeight }
            .maxWithOrNull(compareBy({ short(it) }, { it.codec?.startsWith("avc1") == true }))
            ?: info.videoOnlyStreams.filter { it.format?.suffix == "mp4" }.minByOrNull { short(it) }
            ?: info.videoStreams.filter { it.format?.suffix == "mp4" }.maxByOrNull { short(it) }
            ?: throw IllegalStateException("Không có luồng mp4")
        val out = File(context.cacheDir, "yt_${id}_${stream.width}x${stream.height}.mp4")
        if (!out.exists() || out.length() < 1000) {
            download(stream.content, out, "Tải ${stream.height}p", progress)
        }
        return Fetched(out, info.name, stream.width, stream.height)
    }

    // Ranged download with PARALLEL connections (YouTube throttles per connection)
    private fun download(url: String, out: File, label: String, progress: (String) -> Unit) {
        val head = client.newCall(Request.Builder().url(url).head().addHeader("User-Agent", UA).build()).execute()
        val total = head.header("Content-Length")?.toLongOrNull() ?: -1L
        val ranged = total > 0 && head.header("Accept-Ranges")?.contains("bytes") == true
        head.close()
        val tmp = File(out.path + ".part")
        if (!ranged) {
            client.newCall(Request.Builder().url(url).addHeader("User-Agent", UA).build()).execute().use { resp ->
                tmp.outputStream().use { resp.body!!.byteStream().copyTo(it) }
            }
            tmp.renameTo(out); return
        }
        RandomAccessFile(tmp, "rw").use { it.setLength(total) }
        val done = AtomicLong(0)
        val pool = Executors.newFixedThreadPool(PARALLEL)
        val chunk = (total + PARALLEL - 1) / PARALLEL
        val errors = java.util.Collections.synchronizedList(ArrayList<Throwable>())
        val futures = (0 until PARALLEL).map { k ->
            pool.submit {
                val start = k * chunk; val end = minOf(total - 1, start + chunk - 1)
                if (start > end) return@submit
                try {
                    val req = Request.Builder().url(url).addHeader("User-Agent", UA).addHeader("Range", "bytes=$start-$end").build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.code !in 200..299) throw IllegalStateException("HTTP ${resp.code}")
                        RandomAccessFile(tmp, "rw").use { raf ->
                            raf.seek(start)
                            val buf = ByteArray(1 shl 16)
                            resp.body!!.byteStream().use { ins ->
                                while (true) {
                                    val n = ins.read(buf); if (n < 0) break
                                    raf.write(buf, 0, n)
                                    val d = done.addAndGet(n.toLong())
                                    if (d % (1 shl 20) < (1 shl 16)) progress("$label ${d * 100 / total}%")
                                }
                            }
                        }
                    }
                } catch (e: Throwable) { errors += e }
            }
        }
        futures.forEach { it.get() }
        pool.shutdown()
        if (errors.isNotEmpty()) { tmp.delete(); throw IllegalStateException("Tải lỗi: ${errors.first().message}") }
        tmp.renameTo(out)
    }
}

// Single-frame seek for preview (slow per call, fine for UI)
class FrameSource(path: String) : AutoCloseable {
    private val mmr = MediaMetadataRetriever().apply { setDataSource(path) }
    val durationSec: Double = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDouble() ?: 0.0) / 1000.0

    // Synchronized: the slider and auto-detection read frames from different threads
    // exact = false returns the nearest keyframe, much faster when the precise frame does not matter
    @Synchronized fun frameAt(sec: Double, exact: Boolean = true): Bitmap? =
        mmr.getFrameAtTime((sec * 1_000_000).toLong(), if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC)

    override fun close() { mmr.release() }
}

// Sequential hardware decode with MediaCodec; emits frames at sampleFps without re-seeking
class SequentialDecoder(private val path: String) {
    val durationSec: Double
    private val rotation: Int

    init {
        val m = MediaMetadataRetriever().apply { setDataSource(path) }
        try {
            durationSec = (m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDouble() ?: 0.0) / 1000.0
            rotation = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        } finally { m.release() }
    }

    fun forEachFrame(sampleFps: Double, isCancelled: () -> Boolean, onFrame: (Double, YuvFrame) -> Unit) {
        val ex = MediaExtractor().apply { setDataSource(path) }
        var track = -1; var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) { track = i; fmt = f; break }
        }
        require(track >= 0 && fmt != null) { "Không có track video" }
        ex.selectTrack(track)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val stepUs = (1_000_000 / sampleFps).toLong()
        var nextUs = 0L
        val info = MediaCodec.BufferInfo()
        var inputDone = false; var outputDone = false
        try {
            while (!outputDone && !isCancelled()) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, n, ex.sampleTime, 0); ex.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    val take = info.size > 0 && info.presentationTimeUs >= nextUs
                    if (take) {
                        val img = codec.getOutputImage(outIdx)
                        if (img != null) {
                            val yf = YuvFrame.from(img, rotation)
                            img.close()
                            onFrame(info.presentationTimeUs / 1_000_000.0, yf)
                        }
                        while (nextUs <= info.presentationTimeUs) nextUs += stepUs
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                }
            }
        } finally {
            codec.stop(); codec.release(); ex.release()
        }
    }

    // One decoded frame per time (keyframe before it, or the frame at it when exact), same codec path (colours) as forEachFrame
    fun framesAt(times: List<Double>, isCancelled: () -> Boolean, exact: Boolean = false, onFrame: (Double, YuvFrame) -> Unit) {
        val ex = MediaExtractor().apply { setDataSource(path) }
        var track = -1; var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) { track = i; fmt = f; break }
        }
        require(track >= 0 && fmt != null) { "Không có track video" }
        ex.selectTrack(track)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        try {
            for (t in times) {
                if (isCancelled()) break
                ex.seekTo((t * 1_000_000).toLong(), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                codec.flush()
                var inputDone = false
                var got = false
                while (!got) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val n = ex.readSampleData(codec.getInputBuffer(inIdx)!!, 0)
                            if (n < 0) { codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                            else { codec.queueInputBuffer(inIdx, 0, n, ex.sampleTime, 0); ex.advance() }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    if (outIdx >= 0) {
                        if (info.size > 0 && (!exact || info.presentationTimeUs >= (t * 1_000_000).toLong() - 1000)) {
                            codec.getOutputImage(outIdx)?.let { img ->
                                val yf = YuvFrame.from(img, rotation)
                                img.close()
                                onFrame(info.presentationTimeUs / 1_000_000.0, yf)
                            }
                            got = true
                        } else if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) got = true
                        codec.releaseOutputBuffer(outIdx, false)
                    }
                }
            }
        } finally {
            codec.stop(); codec.release(); ex.release()
        }
    }
}
