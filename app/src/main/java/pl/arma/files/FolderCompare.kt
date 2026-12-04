package pl.arma.files

import android.net.Uri
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

/**
 * Porównanie dwóch folderów z dowolnych źródeł (telefon, FTP, SFTP, SMB,
 * WebDAV). Foldery obecne po obu stronach są przechodzone w głąb; folder tylko
 * po jednej stronie jest jednym wierszem — kopiuje się go w całości.
 */
class FolderCompare(private val list: suspend (Uri) -> List<FileItem>) {

    enum class Status {
        ONLY_LEFT,
        ONLY_RIGHT,
        NEWER_LEFT,
        NEWER_RIGHT,
        /** Różny rozmiar przy tej samej (albo nieznanej) dacie. */
        DIFFERENT,
        /** Plik po jednej stronie, folder o tej nazwie po drugiej. */
        TYPE_MISMATCH,
        SAME
    }

    data class Row(
        val path: String,
        val status: Status,
        val left: FileItem?,
        val right: FileItem?,
        /** Foldery, w których leży element po każdej stronie — cel kopiowania. */
        val leftParent: Uri,
        val rightParent: Uri
    ) {
        val isDirectory: Boolean get() = (left ?: right)?.isDirectory == true
    }

    data class Result(val rows: List<Row>, val same: Int, val truncated: Boolean)

    /** [onProgress] dostaje liczbę już porównanych elementów. */
    suspend fun compare(left: Uri, right: Uri, onProgress: (Int) -> Unit = {}): Result {
        val rows = ArrayList<Row>()
        var same = 0
        var seen = 0
        var truncated = false

        suspend fun walk(l: Uri, r: Uri, prefix: String) {
            coroutineContext.ensureActive()
            val leftItems = list(l).associateBy { it.name }
            val rightItems = list(r).associateBy { it.name }
            val names = (leftItems.keys + rightItems.keys).sortedWith(String.CASE_INSENSITIVE_ORDER)
            for (name in names) {
                if (seen >= MAX_ITEMS) {
                    truncated = true
                    return
                }
                seen++
                onProgress(seen)
                val a = leftItems[name]
                val b = rightItems[name]
                val path = if (prefix.isEmpty()) name else "$prefix/$name"
                val status = statusOf(a, b)
                when {
                    status == Status.SAME && a!!.isDirectory -> walk(a.uri, b!!.uri, path)
                    status == Status.SAME -> same++
                    else -> rows += Row(path, status, a, b, l, r)
                }
                if (truncated) return
            }
        }

        walk(left, right, "")
        return Result(rows, same, truncated)
    }

    companion object {
        /** Zapas na zaokrąglenia dat: FAT ma 2 s, FTP często pełne minuty bez sekund. */
        const val TIME_TOLERANCE_MS = 2_000L
        const val MAX_ITEMS = 20_000

        fun statusOf(a: FileItem?, b: FileItem?): Status = when {
            a == null -> Status.ONLY_RIGHT
            b == null -> Status.ONLY_LEFT
            a.isDirectory != b.isDirectory -> Status.TYPE_MISMATCH
            a.isDirectory -> Status.SAME
            a.size == b.size && (a.lastModified <= 0 || b.lastModified <= 0 || abs(a.lastModified - b.lastModified) <= TIME_TOLERANCE_MS) -> Status.SAME
            a.lastModified > 0 && b.lastModified > 0 && abs(a.lastModified - b.lastModified) > TIME_TOLERANCE_MS ->
                if (a.lastModified > b.lastModified) Status.NEWER_LEFT else Status.NEWER_RIGHT
            else -> Status.DIFFERENT
        }

        /** Co kopiuje „w prawo”: brakujące po prawej i nowsze po lewej. */
        fun toRight(rows: List<Row>): List<Row> = rows.filter { it.status == Status.ONLY_LEFT || it.status == Status.NEWER_LEFT }

        fun toLeft(rows: List<Row>): List<Row> = rows.filter { it.status == Status.ONLY_RIGHT || it.status == Status.NEWER_RIGHT }
    }
}
