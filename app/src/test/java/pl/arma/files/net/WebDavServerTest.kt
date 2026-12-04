package pl.arma.files.net

import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.Socket

class WebDavServerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var share: File
    private lateinit var outside: File
    private lateinit var server: WebDavServer
    private val client = OkHttpClient()
    private val base get() = "http://127.0.0.1:${server.actualPort}"
    private val auth = Credentials.basic("arma", "sekret")

    @Before
    fun setUp() {
        share = temp.newFolder("rysunki")
        outside = temp.newFile("tajne.txt").apply { writeText("nie wolno") }
        File(share, "rzut.pdf").writeText("PDF-1234567890")
        server = WebDavServer(mapOf("Rysunki" to share), "arma", "sekret", 0, InetAddress.getLoopbackAddress())
        server.start()
    }

    @After
    fun tearDown() = server.stop()

    private fun call(method: String, path: String, body: RequestBody? = null, headers: Map<String, String> = emptyMap(), withAuth: Boolean = true) =
        client.newCall(Request.Builder().url(base + path).method(method, body).apply {
            if (withAuth) header("Authorization", auth)
            headers.forEach { (k, v) -> header(k, v) }
        }.build()).execute()

    @Test
    fun `bez hasla 401, ze zlym haslem 401`() {
        assertEquals(401, call("PROPFIND", "/", headers = mapOf("Depth" to "1"), withAuth = false).use { it.code })
        val wrong = client.newCall(Request.Builder().url("$base/").method("PROPFIND", null).header("Authorization", Credentials.basic("arma", "zle")).build()).execute()
        assertEquals(401, wrong.use { it.code })
    }

    @Test
    fun `korzen i folder w PROPFIND`() {
        val root = call("PROPFIND", "/", headers = mapOf("Depth" to "1")).use { it.code to it.body!!.string() }
        assertEquals(207, root.first)
        assertTrue(root.second.contains("<D:href>/Rysunki/</D:href>"))
        val dir = call("PROPFIND", "/Rysunki/", headers = mapOf("Depth" to "1")).use { it.body!!.string() }
        assertTrue(dir.contains("/Rysunki/rzut.pdf"))
        assertTrue(dir.contains("<D:getcontentlength>14</D:getcontentlength>"))
    }

    @Test
    fun `wysylanie, pobieranie i zakres`() {
        val put = call("PUT", "/Rysunki/nowy%20plik%20%C5%BC.txt", "zażółć".toRequestBody("text/plain".toMediaType()))
        assertEquals(201, put.use { it.code })
        assertEquals("zażółć", File(share, "nowy plik ż.txt").readText())
        assertEquals("zażółć", call("GET", "/Rysunki/nowy%20plik%20%C5%BC.txt").use { it.body!!.string() })
        val part = call("GET", "/Rysunki/rzut.pdf", headers = mapOf("Range" to "bytes=4-7"))
        assertEquals(206, part.code)
        assertEquals("1234", part.use { it.body!!.string() })
        // Nadpisanie istniejącego: 204.
        assertEquals(204, call("PUT", "/Rysunki/rzut.pdf", "nowe".toRequestBody()).use { it.code })
        assertEquals("nowe", File(share, "rzut.pdf").readText())
    }

    @Test
    fun `wysylanie w kawalkach`() {
        val chunked = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = -1L
            override fun writeTo(sink: BufferedSink) {
                repeat(1000) { sink.writeUtf8("linia $it\n") }
            }
        }
        assertEquals(201, call("PUT", "/Rysunki/duzy.txt", chunked).use { it.code })
        val text = File(share, "duzy.txt").readText()
        assertTrue(text.startsWith("linia 0\n") && text.endsWith("linia 999\n"))
        // To samo połączenie obsługuje kolejne zapytanie.
        assertEquals(207, call("PROPFIND", "/Rysunki/", headers = mapOf("Depth" to "0")).use { it.code })
    }

    @Test
    fun `foldery, przenoszenie, kopiowanie i usuwanie`() {
        assertEquals(201, call("MKCOL", "/Rysunki/archiwum").use { it.code })
        assertEquals(405, call("MKCOL", "/Rysunki/archiwum").use { it.code })
        assertEquals(201, call("COPY", "/Rysunki/rzut.pdf", headers = mapOf("Destination" to "$base/Rysunki/archiwum/kopia.pdf")).use { it.code })
        assertEquals(412, call("MOVE", "/Rysunki/rzut.pdf", headers = mapOf("Destination" to "$base/Rysunki/archiwum/kopia.pdf", "Overwrite" to "F")).use { it.code })
        assertEquals(204, call("MOVE", "/Rysunki/rzut.pdf", headers = mapOf("Destination" to "$base/Rysunki/archiwum/kopia.pdf")).use { it.code })
        assertFalse(File(share, "rzut.pdf").exists())
        assertEquals(204, call("DELETE", "/Rysunki/archiwum").use { it.code })
        assertFalse(File(share, "archiwum").exists())
        assertEquals(403, call("DELETE", "/Rysunki").use { it.code })
        assertTrue(share.isDirectory)
    }

    @Test
    fun `nie da sie wyjsc poza udzial`() {
        // Klient HTTP sam normalizuje „..”, więc piszemy surowe zapytania.
        fun raw(path: String): Int = Socket("127.0.0.1", server.actualPort).use { s ->
            s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: x\r\nAuthorization: $auth\r\nConnection: close\r\n\r\n".toByteArray())
            s.getInputStream().bufferedReader().readLine().split(' ')[1].toInt()
        }
        assertEquals(400, raw("/Rysunki/../tajne.txt"))
        assertEquals(400, raw("/Rysunki/%2E%2E/tajne.txt"))
        assertEquals(400, raw("/Rysunki/..%2Ftajne.txt"))
        assertEquals(404, raw("/Inny/tajne.txt"))
        // Dowiązanie symboliczne wskazujące poza udział.
        java.nio.file.Files.createSymbolicLink(File(share, "link").toPath(), outside.toPath())
        assertEquals(404, raw("/Rysunki/link"))
        val move = call("MOVE", "/Rysunki/rzut.pdf", headers = mapOf("Destination" to "$base/Rysunki/%2E%2E/x.pdf")).use { it.code }
        assertEquals(400, move)
        assertEquals("nie wolno", outside.readText())
    }

    @Test
    fun `LOCK zwraca znacznik, OPTIONS oglasza DAV`() {
        val lock = call("LOCK", "/Rysunki/rzut.pdf", "<lockinfo/>".toRequestBody())
        assertEquals(200, lock.code)
        assertTrue(lock.header("Lock-Token")!!.startsWith("<opaquelocktoken:"))
        lock.close()
        assertEquals("1, 2", call("OPTIONS", "/").use { it.header("DAV") })
    }
}
