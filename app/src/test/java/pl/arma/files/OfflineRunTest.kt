package pl.arma.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineRunTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `kilka usuniec zawsze przechodzi`() {
        assertFalse(DeletionGuard.holds(deleting = 10, known = 12, serverLooksEmpty = false, allowed = false))
        assertFalse(DeletionGuard.holds(deleting = 0, known = 0, serverLooksEmpty = false, allowed = false))
    }

    @Test
    fun `wiecej niz polowa plikow jest wstrzymana`() {
        assertTrue(DeletionGuard.holds(deleting = 60, known = 100, serverLooksEmpty = false, allowed = false))
        assertFalse(DeletionGuard.holds(deleting = 40, known = 100, serverLooksEmpty = false, allowed = false))
    }

    @Test
    fun `pusty serwer wstrzymuje nawet jeden plik`() {
        assertTrue(DeletionGuard.holds(deleting = 1, known = 3, serverLooksEmpty = true, allowed = false))
    }

    @Test
    fun `zgoda uzytkownika zdejmuje bezpiecznik`() {
        assertFalse(DeletionGuard.holds(deleting = 500, known = 500, serverLooksEmpty = true, allowed = true))
    }

    @Test
    fun `przebieg liczy pliki takze ponad limit listy`() {
        val run = SyncRun(dryRun = true)
        repeat(SyncRun.MAX_ACTIONS + 5) { run.record(SyncAction("p$it", SyncKind.DOWNLOAD, 10)) }
        run.record(SyncAction("folder", SyncKind.DELETE_LOCAL, 100, files = 7))
        assertEquals(SyncRun.MAX_ACTIONS, run.actions.size)
        assertEquals(SyncRun.MAX_ACTIONS + 5, run.counts[SyncKind.DOWNLOAD])
        assertEquals(7, run.counts[SyncKind.DELETE_LOCAL])
    }

    @Test
    fun `historia zapisuje i czyta przebiegi, najnowszy pierwszy`() {
        val history = OfflineHistory(temp.newFolder("h"))
        val first = SyncRecord(1, 2, SyncResult.OK, mapOf(SyncKind.DOWNLOAD to 2), listOf(SyncAction("a/b.pdf", SyncKind.DOWNLOAD, 1234)))
        val second = SyncRecord(
            3, 4, SyncResult.BLOCKED, mapOf(SyncKind.HELD to 40),
            listOf(SyncAction("rysunki", SyncKind.HELD, 99, files = 40, detail = "x \"y\" ż")), message = "błąd"
        )
        history.append("e1", first)
        history.append("e1", second)
        val read = history.read("e1")
        assertEquals(listOf(second, first), read)
        assertTrue(history.read("inny").isEmpty())
    }

    @Test
    fun `historia trzyma najwyzej limit przebiegow`() {
        val history = OfflineHistory(temp.newFolder("h2"))
        repeat(OfflineHistory.LIMIT + 7) { history.append("e", SyncRecord(it.toLong(), it.toLong(), SyncResult.OK, emptyMap(), emptyList())) }
        val read = history.read("e")
        assertEquals(OfflineHistory.LIMIT, read.size)
        assertEquals((OfflineHistory.LIMIT + 6).toLong(), read.first().start)
    }
}
