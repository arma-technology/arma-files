package pl.arma.files

import android.net.Uri
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import pl.arma.files.FolderCompare.Status

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FolderCompareTest {

    /** Drzewo plików w pamięci: ścieżka → (rozmiar, data); ścieżka kończąca się „/” to folder. */
    private fun tree(scheme: String, vararg entries: Pair<String, Pair<Long, Long>>): suspend (Uri) -> List<FileItem> {
        val all = entries.toMap()
        return { uri ->
            val base = uri.path.orEmpty().trimEnd('/')
            all.keys.mapNotNull { key ->
                val path = "/" + key.trimEnd('/')
                if (path.substringBeforeLast('/') != base) return@mapNotNull null
                val dir = key.endsWith("/")
                val (size, modified) = all.getValue(key)
                FileItem(Uri.parse("$scheme://x$path"), path.substringAfterLast('/'), if (dir) DIRECTORY_MIME else "text/plain", size, modified, dir)
            }
        }
    }

    private suspend fun compare(left: suspend (Uri) -> List<FileItem>, right: suspend (Uri) -> List<FileItem>) =
        FolderCompare { uri -> if (uri.scheme == "l") left(uri) else right(uri) }.compare(Uri.parse("l://x"), Uri.parse("r://x"))

    @Test
    fun `rozpoznaje brakujace, nowsze, rozne i takie same`() = runTest {
        val left = tree("l",
            "a.txt" to (10L to 1_000_000L),
            "nowy.txt" to (5L to 9_000_000L),
            "rozny.txt" to (7L to 5_000_000L),
            "tylkoL.txt" to (1L to 1L),
            "dok/" to (0L to 0L),
            "dok/x.pdf" to (3L to 100_000L)
        )
        val right = tree("r",
            "a.txt" to (10L to 1_001_000L),
            "nowy.txt" to (6L to 2_000_000L),
            "rozny.txt" to (8L to 5_000_000L),
            "tylkoP/" to (0L to 0L),
            "dok/" to (0L to 0L),
            "dok/x.pdf" to (3L to 900_000L)
        )
        val result = compare(left, right)
        val byPath = result.rows.associate { it.path to it.status }
        assertEquals(Status.NEWER_LEFT, byPath["nowy.txt"])
        assertEquals(Status.DIFFERENT, byPath["rozny.txt"])
        assertEquals(Status.ONLY_LEFT, byPath["tylkoL.txt"])
        assertEquals(Status.ONLY_RIGHT, byPath["tylkoP"])
        assertEquals(Status.NEWER_RIGHT, byPath["dok/x.pdf"])
        // a.txt: ta sama wielkość, różnica 1 s mieści się w tolerancji.
        assertEquals(1, result.same)
        assertTrue("a.txt" !in byPath)
    }

    @Test
    fun `folder tylko po jednej stronie to jeden wiersz, bez schodzenia w glab`() = runTest {
        val left = tree("l", "proj/" to (0L to 0L), "proj/a" to (1L to 1L), "proj/b" to (1L to 1L))
        val right = tree("r")
        val result = compare(left, right)
        assertEquals(listOf("proj"), result.rows.map { it.path })
        assertTrue(result.rows.single().isDirectory)
    }

    @Test
    fun `kierunki kopiowania biora tylko jednoznaczne wiersze`() = runTest {
        val left = tree("l", "a" to (1L to 9_000_000L), "b" to (1L to 1L), "c" to (2L to 0L))
        val right = tree("r", "a" to (1L to 1_000_000L), "c" to (3L to 0L), "d" to (1L to 1L))
        val rows = compare(left, right).rows
        assertEquals(setOf("a", "b"), FolderCompare.toRight(rows).map { it.path }.toSet())
        assertEquals(setOf("d"), FolderCompare.toLeft(rows).map { it.path }.toSet())
        // Cel kopiowania to folder po drugiej stronie.
        assertEquals("r://x", FolderCompare.toRight(rows).first().rightParent.toString())
    }

    @Test
    fun `plik i folder o tej samej nazwie`() {
        val file = FileItem(Uri.parse("l://x/a"), "a", "text/plain", 1, 1, false)
        val dir = FileItem(Uri.parse("r://x/a"), "a", DIRECTORY_MIME, 0, 0, true)
        assertEquals(Status.TYPE_MISMATCH, FolderCompare.statusOf(file, dir))
    }
}
