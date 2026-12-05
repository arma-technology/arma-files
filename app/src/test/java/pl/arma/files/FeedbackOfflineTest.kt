package pl.arma.files

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import pl.arma.files.feedback.FeedbackClient
import pl.arma.files.feedback.FeedbackReport
import pl.arma.files.feedback.FeedbackResult
import pl.arma.files.feedback.FeedbackType
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Brak sieci albo serwera kończy się wynikiem „niedostępne”, a nie wyjątkiem. */
class FeedbackOfflineTest {
    private val report = FeedbackReport(FeedbackType.BUG, "Tytuł zgłoszenia", "Opis dłuższy niż dziesięć znaków", "", null)
    private val quick = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()

    private fun send(url: String) = runBlocking { FeedbackClient(url, "test", quick).send(report) }

    @Test
    fun `serwer nie nasluchuje`() {
        val port = ServerSocket(0).use { it.localPort }
        assertEquals(FeedbackResult.Unavailable, send("http://127.0.0.1:$port/"))
    }

    @Test
    fun `adres sie nie rozwiazuje`() {
        assertEquals(FeedbackResult.Unavailable, send("https://brak-takiej-domeny.invalid/zgloszenia/"))
    }

    @Test
    fun `serwer zrywa polaczenie`() {
        ServerSocket(0).use { server ->
            thread { runCatching { server.accept().use { it.getInputStream().read(); } } }
            assertEquals(FeedbackResult.Unavailable, send("http://127.0.0.1:${server.localPort}/"))
        }
    }

    @Test
    fun `serwer milczy az do limitu czasu`() {
        ServerSocket(0).use { server ->
            thread { runCatching { server.accept().use { Thread.sleep(15_000) } } }
            assertEquals(FeedbackResult.Unavailable, send("http://127.0.0.1:${server.localPort}/"))
        }
    }

    @Test
    fun `zly adres w konfiguracji`() {
        assertEquals(FeedbackResult.Unavailable, send("nie-adres"))
    }
}
