package pl.arma.files.net

import java.io.BufferedInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Prosty serwer WebDAV: telefon jako dysk sieciowy dla komputera w tej samej
 * sieci. Udostępnia tylko wskazane foldery ([shares] — nazwa widoczna dla
 * klienta → folder w telefonie), wymaga loginu i hasła (Basic) i nie wypuszcza
 * poza udostępnione foldery (ścieżki są sprawdzane po rozwinięciu „..”
 * i dowiązań).
 *
 * Wystarcza Eksploratorowi Windows, Finderowi, Nautilusowi/Dolphinowi
 * i rclone: OPTIONS, PROPFIND (głębokość 0 i 1), GET/HEAD z zakresem, PUT
 * (także w kawałkach), DELETE, MKCOL, MOVE, COPY oraz LOCK/UNLOCK, które
 * tylko udają blokadę — bez nich Finder i Windows montują dysk tylko do odczytu.
 */
class WebDavServer(
    private val shares: Map<String, File>,
    private val user: String,
    private val password: String,
    private val port: Int,
    private val bind: InetAddress? = null
) {
    private var socket: ServerSocket? = null
    private var pool: ExecutorService? = null
    private val lastActivity = AtomicLong(System.currentTimeMillis())

    /** Chwila ostatniego zapytania — do wyłączania serwera po bezczynności. */
    val idleSince: Long get() = lastActivity.get()

    val actualPort: Int get() = socket?.localPort ?: port

    @Synchronized
    fun start() {
        if (socket != null) return
        val server = ServerSocket(port, 50, bind)
        socket = server
        val workers = Executors.newFixedThreadPool(MAX_CLIENTS)
        pool = workers
        Thread({
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                workers.execute { serve(client) }
            }
        }, "webdav-accept").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun stop() {
        runCatching { socket?.close() }
        socket = null
        pool?.shutdownNow()
        pool = null
    }

    // ---- połączenie -------------------------------------------------------------

    private class Request(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: InputStream
    ) {
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]
    }

    private fun serve(client: Socket) {
        client.use { s ->
            s.soTimeout = SOCKET_TIMEOUT_MS
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream().buffered()
            try {
                while (true) {
                    val request = readRequest(input) ?: return
                    lastActivity.set(System.currentTimeMillis())
                    val keepAlive = !request.header("connection").equals("close", ignoreCase = true)
                    handle(request, output, keepAlive)
                    // Nieprzeczytaną treść trzeba odrzucić, inaczej kolejne zapytanie zacznie się w jej środku.
                    request.body.skip(Long.MAX_VALUE)
                    output.flush()
                    if (!keepAlive) return
                }
            } catch (_: SocketException) {
            } catch (_: java.net.SocketTimeoutException) {
            } catch (_: IOException) {
            }
        }
    }

    private fun readRequest(input: InputStream): Request? {
        val line = readLine(input) ?: return null
        if (line.isBlank()) return null
        val parts = line.split(' ')
        if (parts.size < 3) throw IOException("Bad request line")
        val headers = HashMap<String, String>()
        var total = 0
        while (true) {
            val h = readLine(input) ?: throw IOException("Unexpected end")
            if (h.isEmpty()) break
            total += h.length
            if (total > MAX_HEADERS) throw IOException("Headers too large")
            val colon = h.indexOf(':')
            if (colon > 0) headers[h.substring(0, colon).trim().lowercase(Locale.ROOT)] = h.substring(colon + 1).trim()
        }
        val body: InputStream = when {
            headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> ChunkedInput(input)
            else -> BoundedInput(input, headers["content-length"]?.toLongOrNull() ?: 0L)
        }
        val rawPath = parts[1].let { target ->
            // Część klientów wysyła pełny adres („http://host/ścieżka”).
            if (target.startsWith("http://") || target.startsWith("https://")) URI(target).rawPath else target
        }.substringBefore('?')
        return Request(parts[0].uppercase(Locale.ROOT), rawPath, headers, body)
    }

    private fun readLine(input: InputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (bytes.size() == 0) null else bytes.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) bytes.write(b)
            if (bytes.size() > MAX_LINE) throw IOException("Line too long")
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    // ---- obsługa ------------------------------------------------------------------

    private fun handle(r: Request, out: OutputStream, keepAlive: Boolean) {
        if (!authorized(r)) {
            // Krótkie opóźnienie spowalnia zgadywanie hasła.
            Thread.sleep(AUTH_DELAY_MS)
            return respond(out, 401, "Unauthorized", keepAlive, extra = mapOf("WWW-Authenticate" to "Basic realm=\"ARMA Files\", charset=\"UTF-8\""))
        }
        if (r.method == "OPTIONS") {
            return respond(out, 200, "", keepAlive, extra = mapOf("DAV" to "1, 2", "MS-Author-Via" to "DAV", "Allow" to ALLOW))
        }
        val segments = decodePath(r.path) ?: return respond(out, 400, "Bad path", keepAlive)
        if (segments.isEmpty()) {
            // Korzeń: udostępnione foldery jako katalogi, tylko do odczytu.
            return when (r.method) {
                "PROPFIND" -> propfindRoot(r, out, keepAlive)
                "GET", "HEAD" -> listingRoot(r, out, keepAlive)
                "LOCK" -> lock(r, out, keepAlive)
                "UNLOCK" -> respond(out, 204, "", keepAlive)
                else -> respond(out, 403, "Forbidden", keepAlive)
            }
        }
        val file = resolve(segments) ?: return respond(out, 404, "Not found", keepAlive)
        when (r.method) {
            "PROPFIND" -> propfind(r, segments, file, out, keepAlive)
            "GET", "HEAD" -> get(r, segments, file, out, keepAlive)
            "PUT" -> put(r, file, out, keepAlive)
            "DELETE" -> delete(segments, file, out, keepAlive)
            "MKCOL" -> mkcol(r, file, out, keepAlive)
            "MOVE", "COPY" -> moveOrCopy(r, segments, file, out, keepAlive)
            "LOCK" -> lock(r, out, keepAlive)
            "UNLOCK" -> respond(out, 204, "", keepAlive)
            "PROPPATCH" -> proppatch(r, out, keepAlive)
            else -> respond(out, 405, "Method not allowed", keepAlive, extra = mapOf("Allow" to ALLOW))
        }
    }

    private fun authorized(r: Request): Boolean {
        val header = r.header("authorization") ?: return false
        if (!header.startsWith("Basic ", ignoreCase = true)) return false
        val decoded = runCatching { String(Base64.getDecoder().decode(header.substring(6).trim()), Charsets.UTF_8) }.getOrNull() ?: return false
        val expected = "$user:$password".toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(decoded.toByteArray(Charsets.UTF_8), expected)
    }

    /** Segmenty ścieżki po zdekodowaniu; null przy „..”, ukośnikach i bajtach zerowych. */
    private fun decodePath(raw: String): List<String>? {
        val parts = raw.split('/').filter { it.isNotEmpty() }.map {
            runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
        }
        if (parts.any { it == "." || it == ".." || it.contains('/') || it.contains('\\') || it.contains('\u0000') }) return null
        return parts
    }

    /** Plik w udostępnionym folderze; null, gdy udział nie istnieje albo ścieżka z niego wychodzi. */
    private fun resolve(segments: List<String>): File? {
        val root = shares[segments.first()] ?: return null
        val file = segments.drop(1).fold(root) { dir, name -> File(dir, name) }
        val base = root.canonicalFile
        val target = file.canonicalFile
        // Dowiązanie symboliczne mogłoby wskazać poza udział.
        if (target != base && !target.path.startsWith(base.path + File.separator)) return null
        return file
    }

    private fun href(segments: List<String>, directory: Boolean): String =
        "/" + segments.joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") } + if (directory && segments.isNotEmpty()) "/" else ""

    private fun propfindRoot(r: Request, out: OutputStream, keepAlive: Boolean) {
        val depth = r.header("depth") ?: "1"
        val xml = StringBuilder(MULTISTATUS_OPEN)
        xml.append(responseXml(href(emptyList(), true), "", true, 0, System.currentTimeMillis()))
        if (depth != "0") shares.forEach { (name, dir) ->
            xml.append(responseXml(href(listOf(name), true), name, true, 0, dir.lastModified()))
        }
        xml.append(MULTISTATUS_CLOSE)
        respond(out, 207, xml.toString(), keepAlive, type = XML)
    }

    private fun propfind(r: Request, segments: List<String>, file: File, out: OutputStream, keepAlive: Boolean) {
        if (!file.exists()) return respond(out, 404, "Not found", keepAlive)
        val depth = r.header("depth") ?: "1"
        val xml = StringBuilder(MULTISTATUS_OPEN)
        xml.append(responseXml(href(segments, file.isDirectory), file.name, file.isDirectory, file.length(), file.lastModified()))
        if (file.isDirectory && depth != "0") {
            file.listFiles().orEmpty().sortedBy { it.name.lowercase() }.forEach { child ->
                xml.append(responseXml(href(segments + child.name, child.isDirectory), child.name, child.isDirectory, child.length(), child.lastModified()))
            }
        }
        xml.append(MULTISTATUS_CLOSE)
        respond(out, 207, xml.toString(), keepAlive, type = XML)
    }

    private fun responseXml(href: String, name: String, directory: Boolean, size: Long, modified: Long): String {
        val props = StringBuilder()
        props.append("<D:displayname>").append(escape(name)).append("</D:displayname>")
        props.append("<D:getlastmodified>").append(httpDate(modified)).append("</D:getlastmodified>")
        props.append("<D:creationdate>").append(isoDate(modified)).append("</D:creationdate>")
        if (directory) {
            props.append("<D:resourcetype><D:collection/></D:resourcetype>")
        } else {
            props.append("<D:resourcetype/>")
            props.append("<D:getcontentlength>").append(size).append("</D:getcontentlength>")
            props.append("<D:getcontenttype>").append(escape(contentType(name))).append("</D:getcontenttype>")
            props.append("<D:getetag>\"").append(java.lang.Long.toHexString(modified)).append('-').append(java.lang.Long.toHexString(size)).append("\"</D:getetag>")
        }
        props.append("<D:supportedlock><D:lockentry><D:lockscope><D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype></D:lockentry></D:supportedlock>")
        return "<D:response><D:href>${escape(href)}</D:href><D:propstat><D:prop>$props</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
    }

    private fun get(r: Request, segments: List<String>, file: File, out: OutputStream, keepAlive: Boolean) {
        if (!file.exists()) return respond(out, 404, "Not found", keepAlive)
        if (file.isDirectory) {
            val rows = file.listFiles().orEmpty().sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })).joinToString("") {
                "<li><a href=\"${escape(href(segments + it.name, it.isDirectory))}\">${escape(it.name)}${if (it.isDirectory) "/" else ""}</a></li>"
            }
            return respond(out, 200, page(segments.last(), rows), keepAlive, type = HTML, head = r.method == "HEAD")
        }
        val length = file.length()
        val range = r.header("range")?.let { parseRange(it, length) }
        val start = range?.first ?: 0L
        val end = range?.second ?: (length - 1)
        val count = (end - start + 1).coerceAtLeast(0)
        val headers = linkedMapOf(
            "Content-Type" to contentType(file.name),
            "Content-Length" to count.toString(),
            "Last-Modified" to httpDate(file.lastModified()),
            "Accept-Ranges" to "bytes",
            "Connection" to if (keepAlive) "keep-alive" else "close"
        )
        if (range != null) headers["Content-Range"] = "bytes $start-$end/$length"
        writeHead(out, if (range != null) 206 else 200, headers)
        if (r.method == "HEAD") return
        file.inputStream().use { input ->
            input.skip(start)
            var left = count
            val buffer = ByteArray(64 * 1024)
            while (left > 0) {
                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (n <= 0) break
                out.write(buffer, 0, n)
                left -= n
                lastActivity.set(System.currentTimeMillis())
            }
        }
    }

    private fun parseRange(header: String, length: Long): Pair<Long, Long>? {
        val spec = header.removePrefix("bytes=").split(',').first().trim()
        val dash = spec.indexOf('-')
        if (dash < 0 || length == 0L) return null
        val a = spec.substring(0, dash).toLongOrNull()
        val b = spec.substring(dash + 1).toLongOrNull()
        return when {
            a == null && b != null -> (length - b).coerceAtLeast(0) to length - 1
            a != null && a < length -> a to (b ?: (length - 1)).coerceAtMost(length - 1)
            else -> null
        }
    }

    private fun put(r: Request, file: File, out: OutputStream, keepAlive: Boolean) {
        if (file.isDirectory) return respond(out, 405, "Is a folder", keepAlive)
        val parent = file.parentFile
        if (parent == null || !parent.isDirectory) return respond(out, 409, "No parent folder", keepAlive)
        val existed = file.exists()
        // Najpierw do pliku tymczasowego: przerwane wysyłanie nie niszczy starej wersji.
        val temp = File(parent, ".${file.name}.webdav-part")
        try {
            temp.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = r.body.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    lastActivity.set(System.currentTimeMillis())
                }
            }
            if (existed) file.delete()
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
        respond(out, if (existed) 204 else 201, "", keepAlive)
    }

    private fun delete(segments: List<String>, file: File, out: OutputStream, keepAlive: Boolean) {
        if (segments.size == 1) return respond(out, 403, "Cannot delete a share", keepAlive)
        if (!file.exists()) return respond(out, 404, "Not found", keepAlive)
        if (!file.deleteRecursively()) return respond(out, 500, "Could not delete", keepAlive)
        respond(out, 204, "", keepAlive)
    }

    private fun mkcol(r: Request, file: File, out: OutputStream, keepAlive: Boolean) {
        if ((r.header("content-length")?.toLongOrNull() ?: 0L) > 0) return respond(out, 415, "Unsupported body", keepAlive)
        if (file.exists()) return respond(out, 405, "Exists", keepAlive)
        if (file.parentFile?.isDirectory != true) return respond(out, 409, "No parent folder", keepAlive)
        if (!file.mkdir()) return respond(out, 500, "Could not create", keepAlive)
        respond(out, 201, "", keepAlive)
    }

    private fun moveOrCopy(r: Request, segments: List<String>, file: File, out: OutputStream, keepAlive: Boolean) {
        if (segments.size == 1 && r.method == "MOVE") return respond(out, 403, "Cannot move a share", keepAlive)
        if (!file.exists()) return respond(out, 404, "Not found", keepAlive)
        val destination = r.header("destination") ?: return respond(out, 400, "No destination", keepAlive)
        val path = runCatching { URI(destination).rawPath }.getOrNull() ?: destination
        val targetSegments = decodePath(path) ?: return respond(out, 400, "Bad destination", keepAlive)
        if (targetSegments.size < 2) return respond(out, 403, "Forbidden", keepAlive)
        val target = resolve(targetSegments) ?: return respond(out, 409, "Bad destination", keepAlive)
        if (target.canonicalPath == file.canonicalPath) return respond(out, 403, "Same file", keepAlive)
        if (target.canonicalPath.startsWith(file.canonicalPath + File.separator)) return respond(out, 409, "Into itself", keepAlive)
        if (target.parentFile?.isDirectory != true) return respond(out, 409, "No parent folder", keepAlive)
        val overwrite = !r.header("overwrite").equals("F", ignoreCase = true)
        val existed = target.exists()
        if (existed && !overwrite) return respond(out, 412, "Exists", keepAlive)
        if (existed) target.deleteRecursively()
        val ok = if (r.method == "MOVE") {
            file.renameTo(target) || (file.copyRecursively(target, overwrite = true) && file.deleteRecursively())
        } else {
            file.copyRecursively(target, overwrite = true)
        }
        if (!ok) return respond(out, 500, "Failed", keepAlive)
        respond(out, if (existed) 204 else 201, "", keepAlive)
    }

    /** Blokada na niby: klient dostaje znacznik, ale nic nie jest naprawdę blokowane. */
    private fun lock(r: Request, out: OutputStream, keepAlive: Boolean) {
        val token = "opaquelocktoken:" + UUID.randomUUID()
        val xml = """<?xml version="1.0" encoding="utf-8"?><D:prop xmlns:D="DAV:"><D:lockdiscovery><D:activelock>""" +
            "<D:locktype><D:write/></D:locktype><D:lockscope><D:exclusive/></D:lockscope><D:depth>infinity</D:depth>" +
            "<D:timeout>Second-3600</D:timeout><D:locktoken><D:href>$token</D:href></D:locktoken>" +
            "</D:activelock></D:lockdiscovery></D:prop>"
        respond(out, 200, xml, keepAlive, type = XML, extra = mapOf("Lock-Token" to "<$token>"))
    }

    /** Właściwości (np. daty z Windows) przyjmujemy bez zapisywania — wystarcza to klientom. */
    private fun proppatch(r: Request, out: OutputStream, keepAlive: Boolean) {
        val xml = MULTISTATUS_OPEN + "<D:response><D:href>${escape(r.path)}</D:href><D:propstat><D:prop/><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>" + MULTISTATUS_CLOSE
        respond(out, 207, xml, keepAlive, type = XML)
    }

    private fun listingRoot(r: Request, out: OutputStream, keepAlive: Boolean) {
        val rows = shares.keys.sorted().joinToString("") { "<li><a href=\"${escape(href(listOf(it), true))}\">${escape(it)}/</a></li>" }
        respond(out, 200, page("ARMA Files", rows), keepAlive, type = HTML, head = r.method == "HEAD")
    }

    private fun page(title: String, rows: String) =
        "<!doctype html><meta charset=\"utf-8\"><title>${escape(title)}</title><h1>${escape(title)}</h1><ul>$rows</ul>"

    // ---- odpowiedzi -------------------------------------------------------------

    private fun respond(
        out: OutputStream,
        code: Int,
        body: String,
        keepAlive: Boolean,
        type: String = "text/plain; charset=utf-8",
        extra: Map<String, String> = emptyMap(),
        head: Boolean = false
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = linkedMapOf("Content-Length" to bytes.size.toString(), "Connection" to if (keepAlive) "keep-alive" else "close")
        if (bytes.isNotEmpty()) headers["Content-Type"] = type
        headers.putAll(extra)
        writeHead(out, code, headers)
        if (!head) out.write(bytes)
    }

    private fun writeHead(out: OutputStream, code: Int, headers: Map<String, String>) {
        val head = StringBuilder("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n")
        head.append("Server: ARMA Files\r\n").append("Date: ").append(httpDate(System.currentTimeMillis())).append("\r\n")
        headers.forEach { (k, v) -> head.append(k).append(": ").append(v).append("\r\n") }
        head.append("\r\n")
        out.write(head.toString().toByteArray(Charsets.UTF_8))
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 201 -> "Created"; 204 -> "No Content"; 206 -> "Partial Content"; 207 -> "Multi-Status"
        400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"
        409 -> "Conflict"; 412 -> "Precondition Failed"; 415 -> "Unsupported Media Type"; else -> "Error"
    }

    private class BoundedInput(input: InputStream, private var left: Long) : FilterInputStream(input) {
        override fun read(): Int = if (left <= 0) -1 else super.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = super.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
        override fun skip(n: Long): Long {
            var skipped = 0L
            val buffer = ByteArray(8192)
            while (skipped < n && left > 0) {
                val r = read(buffer, 0, minOf(buffer.size.toLong(), n - skipped).toInt())
                if (r <= 0) break
                skipped += r
            }
            return skipped
        }
        override fun close() {}
    }

    /** Treść „Transfer-Encoding: chunked” — tak wysyła pliki m.in. Finder. */
    private inner class ChunkedInput(input: InputStream) : FilterInputStream(input) {
        private var left = 0L
        private var done = false
        private fun nextChunk(): Boolean {
            if (done) return false
            if (left > 0) return true
            val line = readLine(`in`) ?: run { done = true; return false }
            val size = line.substringBefore(';').trim().ifEmpty { readLine(`in`)?.substringBefore(';')?.trim() ?: "0" }.toLong(16)
            if (size == 0L) {
                // Końcowe nagłówki aż do pustej linii.
                while (readLine(`in`)?.isNotEmpty() == true) Unit
                done = true
                return false
            }
            left = size
            return true
        }
        override fun read(): Int {
            if (!nextChunk()) return -1
            val b = `in`.read()
            if (b >= 0 && --left == 0L) readLine(`in`)
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!nextChunk()) return -1
            val n = `in`.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) {
                left -= n
                if (left == 0L) readLine(`in`)
            }
            return n
        }
        override fun skip(n: Long): Long {
            var skipped = 0L
            val buffer = ByteArray(8192)
            while (skipped < n) {
                val r = read(buffer, 0, minOf(buffer.size.toLong(), n - skipped).toInt())
                if (r <= 0) break
                skipped += r
            }
            return skipped
        }
        override fun close() {}
    }

    companion object {
        const val DEFAULT_PORT = 8080
        private const val MAX_CLIENTS = 8
        private const val SOCKET_TIMEOUT_MS = 60_000
        private const val AUTH_DELAY_MS = 400L
        private const val MAX_LINE = 16 * 1024
        private const val MAX_HEADERS = 64 * 1024
        private const val XML = "application/xml; charset=utf-8"
        private const val HTML = "text/html; charset=utf-8"
        private const val ALLOW = "OPTIONS, GET, HEAD, PUT, DELETE, PROPFIND, PROPPATCH, MKCOL, MOVE, COPY, LOCK, UNLOCK"
        private const val MULTISTATUS_OPEN = """<?xml version="1.0" encoding="utf-8"?><D:multistatus xmlns:D="DAV:">"""
        private const val MULTISTATUS_CLOSE = "</D:multistatus>"

        private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        private fun httpDate(ms: Long): String = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }.format(Date(ms))

        private fun isoDate(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        fun contentType(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "pdf" -> "application/pdf"; "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "txt" -> "text/plain"
            "dwg" -> "image/vnd.dwg"; "dxf" -> "image/vnd.dxf"; "zip" -> "application/zip"; "mp4" -> "video/mp4"
            else -> "application/octet-stream"
        }

        /** Losowe hasło do wyświetlenia użytkownikowi: bez znaków łatwych do pomylenia. */
        fun randomPassword(length: Int = 12): String {
            val alphabet = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            val random = java.security.SecureRandom()
            return (1..length).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        }
    }
}
