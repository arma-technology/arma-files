package pl.arma.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.arma.files.BatchRename.Options
import pl.arma.files.BatchRename.Problem

class BatchRenameTest {

    @Test
    fun `zamiana tekstu nie rusza rozszerzenia`() {
        val r = BatchRename.preview(listOf("rzut_v1.pdf", "przekroj_v1.dwg"), Options(find = "_v1", replace = "_v2"))
        assertEquals(listOf("rzut_v2.pdf", "przekroj_v2.dwg"), r.map { it.new })
        assertTrue(r.all { it.problem == null })
    }

    @Test
    fun `zwykly tekst traktuje znaki specjalne doslownie`() {
        val r = BatchRename.preview(listOf("a.b(1).txt"), Options(find = "(1)", replace = "$2"))
        assertEquals("a.b$2.txt", r.single().new)
    }

    @Test
    fun `wyrazenie regularne z grupami`() {
        val r = BatchRename.preview(listOf("IMG_20261204_1015.jpg"), Options(find = """IMG_(\d{4})(\d{2})(\d{2})_.*""", replace = "$1-$2-$3", regex = true))
        assertEquals("2026-12-04.jpg", r.single().new)
    }

    @Test
    fun `numerowanie z zerami`() {
        val r = BatchRename.preview(listOf("x.jpg", "y.jpg", "z.png"), Options(template = "Budowa_{n:3}", start = 9))
        assertEquals(listOf("Budowa_009.jpg", "Budowa_010.jpg", "Budowa_011.png"), r.map { it.new })
    }

    @Test
    fun `wykrywa duplikaty, puste, niedozwolone i istniejace`() {
        val dup = BatchRename.preview(listOf("a.txt", "b.txt"), Options(template = "same"))
        assertTrue(dup.all { it.problem == Problem.DUPLICATE })
        assertEquals(Problem.EMPTY, BatchRename.preview(listOf("a"), Options(find = "a", replace = "")).single().problem)
        assertEquals(Problem.INVALID, BatchRename.preview(listOf("a.txt"), Options(find = "a", replace = "x/y")).single().problem)
        assertEquals(Problem.EXISTS, BatchRename.preview(listOf("a.txt"), Options(find = "a", replace = "c"), others = setOf("C.txt")).single().problem)
        // Nazwa, którą zwalnia inny plik z tej samej partii, nie jest zajęta.
        val swap = BatchRename.preview(listOf("a.txt", "b.txt"), Options(find = "a", replace = "b"), others = emptySet())
        assertEquals(Problem.DUPLICATE, swap.first().problem)
    }

    @Test
    fun `zamiana miejscami wymaga nazw tymczasowych`() {
        val entries = listOf(BatchRename.Entry("a.txt", "b.txt"), BatchRename.Entry("b.txt", "a.txt"))
        assertTrue(BatchRename.needsTemporaryNames(entries))
        assertFalse(BatchRename.needsTemporaryNames(listOf(BatchRename.Entry("a.txt", "c.txt"))))
    }

    @Test
    fun `bez zmian nic nie zmienia`() {
        val r = BatchRename.preview(listOf("a.txt"), Options())
        assertFalse(r.single().changed)
        assertNull(r.single().problem)
    }
}
