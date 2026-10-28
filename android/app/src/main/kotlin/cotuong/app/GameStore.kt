package cotuong.app

import android.content.Context
import cotuong.core.MoveTracker
import cotuong.core.Transcript
import java.io.File

// Games kept on the device as shareable text files (title, WXF record, one-line transcript)
object GameStore {
    data class Saved(val id: String, val title: String, val time: Long, val moves: Int, val last: String)

    private const val HEAD = "Cờ Tướng - "

    private fun dir(c: Context) = File(c.filesDir, "games").apply { mkdirs() }

    // Text sent to other apps; importing it back rebuilds the same replay
    fun shareText(title: String, timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>): String {
        val wxf = replayLabels(timeline, moves).drop(1).joinToString(" ") { it.short }
        return "$HEAD$title\n$wxf\n${Transcript.encode(timeline, moves)}\nMở bằng app Cờ Tướng để xem lại ván này."
    }

    // Title of a shared text (cut before the move list when pasted as one line), or a fallback
    fun titleOf(text: String): String =
        text.lineSequence().firstOrNull { it.startsWith(HEAD) }?.removePrefix(HEAD)?.substringBefore(Transcript.TAG)
            ?.split(Regex("\\s\\d+\\.\\s"))?.first()?.trim()?.takeIf { it.isNotEmpty() } ?: "Biên bản được chia sẻ"

    fun save(c: Context, id: String, title: String, timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>) =
        File(dir(c), "$id.txt").writeText(shareText(title, timeline, moves))

    fun load(c: Context, id: String): Pair<String, Pair<List<MoveTracker.Snapshot>, List<MoveTracker.MoveRecord>>>? {
        val text = File(dir(c), "$id.txt").takeIf { it.exists() }?.readText() ?: return null
        return titleOf(text) to (Transcript.decode(text) ?: return null)
    }

    fun delete(c: Context, id: String) { File(dir(c), "$id.txt").delete(); File(dir(c), "$id.meta").delete() }

    // Per-game extras kept beside the record: which side the video had at the bottom, and the source video while it is still cached
    data class Meta(val redAtBottom: Boolean?, val videoPath: String?)

    fun saveMeta(c: Context, id: String, m: Meta) =
        File(dir(c), "$id.meta").writeText("rab=${m.redAtBottom ?: ""}\nvideo=${m.videoPath ?: ""}\n")

    fun meta(c: Context, id: String): Meta {
        val kv = File(dir(c), "$id.meta").takeIf { it.exists() }?.readLines()?.associate { it.substringBefore('=') to it.substringAfter('=', "") }.orEmpty()
        return Meta(kv["rab"]?.toBooleanStrictOrNull(), kv["video"]?.takeIf { it.isNotEmpty() && File(it).exists() })
    }

    fun list(c: Context): List<Saved> = dir(c).listFiles { f -> f.extension == "txt" }.orEmpty()
        .sortedByDescending { it.lastModified() }
        .mapNotNull { f ->
            val text = f.readText()
            val game = Transcript.decode(text) ?: return@mapNotNull null
            Saved(f.nameWithoutExtension, titleOf(text), f.lastModified(), game.second.size, game.first.last().state)
        }
}
