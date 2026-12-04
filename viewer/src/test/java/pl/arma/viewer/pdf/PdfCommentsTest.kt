package pl.arma.viewer.pdf

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import pl.arma.viewer.sheet.SheetSize
import java.io.ByteArrayOutputStream
import java.io.File

/** Komentarze PDF zapisane do pliku i odczytane z powrotem. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfCommentsTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var pdf: File

    @Before
    fun setUp() {
        PdfStructure.init(ApplicationProvider.getApplicationContext())
        pdf = temp.newFile("rysunek.pdf")
        PDDocument().use { d ->
            d.addPage(PDPage(PDRectangle.A4))
            d.addPage(PDPage(PDRectangle.A4).apply { rotation = 90 })
            d.save(pdf)
        }
    }

    private fun open(file: File) = PdfStructure(file, temp.newFolder()).also { s ->
        runBlocking { s.load(listOf(SheetSize(595f, 842f), SheetSize(842f, 595f))) }
    }

    private fun jpeg(): ByteArray {
        val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2266AA.toInt()) }
        return ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it); it.toByteArray() }
    }

    @Test
    fun `komentarz, odpowiedz, stan, prostokat i zdjecie przetrwaja zapis`() = runBlocking {
        val s = open(pdf)
        s.addComment(0, 100f, 100f, "Sprawdzić oprawę", "Artur")
        val parent = s.comments.value.single().id
        s.addReply(parent, "Sprawdzone", "Bas")
        s.setResolved(parent, true, "Artur")
        s.addRectangle(0, 50f, 50f, 200f, 120f, 0xE53935, "Strefa", "Artur")
        s.addPhoto(1, 300f, 200f, jpeg(), "Stan na budowie", "Artur")
        val saved = temp.newFile("zapis.pdf")
        s.saveTo(saved)
        s.close()

        val r = open(saved)
        val all = r.comments.value
        val top = all.filter { it.replyTo == null && !it.status }
        assertEquals(3, top.size)
        val note = top.single { it.text == "Sprawdzić oprawę" }
        assertTrue("komentarz załatwiony", note.resolved)
        val reply = all.single { it.replyTo == note.id && !it.status }
        assertEquals("Sprawdzone", reply.text)
        assertEquals("Bas", reply.author)
        val photo = top.single { it.photo }
        assertEquals(1, photo.page)
        assertNotNull("obraz zdjęcia", r.commentImage(photo.id))
        r.close()
    }

    @Test
    fun `zdjecie stanu zdjete przywraca komentarz, usuniecie usuwa watek`() = runBlocking {
        val s = open(pdf)
        s.addComment(0, 100f, 100f, "A", "Artur")
        val id = s.comments.value.single().id
        s.addReply(id, "B", "Bas")
        s.setResolved(id, true, "Artur")
        s.setResolved(id, false, "Artur")
        val note = s.comments.value.single { it.id == id }
        assertTrue("stan zdjęty", !note.resolved)
        s.deleteComment(id)
        assertTrue("wątek usunięty razem z komentarzem", s.comments.value.isEmpty())
        s.close()
    }
}
