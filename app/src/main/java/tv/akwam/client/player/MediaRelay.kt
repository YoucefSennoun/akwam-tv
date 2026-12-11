package tv.akwam.client.player

import tv.akwam.client.data.ChainTls
import tv.akwam.client.data.Diag
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Loopback HTTP relay that feeds the native [android.widget.VideoView]
 * player from indirect hosts whose TLS the platform media stack rejects
 * (see [ChainTls]).
 *
 * The player only ever talks plain HTTP to 127.0.0.1; each request is
 * forwarded upstream (method, Range and the ticket's headers included) over
 * a chain-completing HTTPS connection, and the response — status, range
 * headers and body — is streamed back untouched. One request per
 * connection (`Connection: close`) is deliberate: MediaPlayer reopens the
 * stream for every range it needs, so keep-alive buys nothing here and
 * closing keeps seek/abandon handling trivial.
 *
 * Tickets are bearer capability URLs: the port is ephemeral, the address
 * is loopback-only, and tokens are random UUIDs revoked when the activity
 * (and therefore this relay) is destroyed.
 */
class MediaRelay {

    private data class Ticket(
        val upstream: String,
        val headers: Map<String, String>
    )

    private val tickets = ConcurrentHashMap<String, Ticket>()

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    var port: Int = -1
        private set

    val isRunning: Boolean get() = server != null && port > 0

    @Synchronized
    fun start() {
        if (isRunning) return
        val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        server = socket
        port = socket.localPort
        acceptThread = Thread({ acceptLoop(socket) }, "akwam-relay-accept").apply {
            isDaemon = true
            start()
        }
        Diag.log("relay", "listening on 127.0.0.1:$port")
    }

    @Synchronized
    fun stop() {
        val socket = server
        server = null
        port = -1
        tickets.clear()
        runCatching { socket?.close() }
        acceptThread = null
    }

    /**
     * Registers [upstream] with the headers to send there and returns a
     * loopback URL for the player. The file name is kept in the path so
     * format sniffers that look at the extension still see `.mp4`.
     */
    fun urlFor(upstream: String, headers: Map<String, String>): String {
        if (tickets.size > 128) tickets.clear()
        val token = UUID.randomUUID().toString()
        tickets[token] = Ticket(upstream, headers)
        val name = upstream.substringAfterLast('/').substringBefore('?')
            .filter { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }
            .take(80)
            .ifBlank { "media.mp4" }
        return "http://127.0.0.1:$port/t/$token/$name"
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            Thread({ handle(client) }, "akwam-relay-io").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handle(client: Socket) {
        var upstream: HttpURLConnection? = null
        client.use { socket ->
            try {
                socket.soTimeout = 60_000
                val reader = BufferedReader(
                    InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1)
                )
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1]
                val headers = HashMap<String, String>()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] =
                            line.substring(colon + 1).trim()
                    }
                }

                val token = path.split('/').getOrNull(2)
                val ticket = token?.let { tickets[it] }
                val out: OutputStream = socket.getOutputStream()

                // The rewritten watch page is served from https://akwam.ss and
                // fetches media from http://127.0.0.1. Chromium treats that as
                // a public-origin request into the local network and, on newer
                // WebViews, requires a Private Network Access preflight. Answer
                // it here; the native player needs none of this.
                if (method == "OPTIONS") {
                    writeResponse(
                        out, 204, "No Content",
                        corsHeaders(headers["access-control-request-headers"]),
                        null
                    )
                    Diag.count("relay.preflight")
                    return
                }

                if (ticket == null) {
                    writeResponse(
                        out, 404, "Not Found",
                        corsHeaders() + mapOf(
                            "Content-Type" to "text/plain",
                            "Content-Length" to "0"
                        ),
                        null
                    )
                    return
                }

                val conn = ChainTls.open(
                    ticket.upstream,
                    ticket.headers,
                    headers["range"]
                ).apply {
                    requestMethod = if (method == "HEAD") "HEAD" else "GET"
                }
                upstream = conn
                val code = conn.responseCode
                val body = if (method == "HEAD") null else
                    runCatching { conn.inputStream }.getOrNull() ?: conn.errorStream
                val responseHeaders = corsHeaders()
                // The download hosts answer application/octet-stream; media
                // elements and demuxers prefer the real type from the path.
                val guessed = guessType(ticket.upstream)
                responseHeaders["Content-Type"] =
                    if (guessed != "application/octet-stream") guessed
                    else conn.contentType?.takeIf { it.isNotBlank() } ?: guessed
                conn.getHeaderField("Content-Range")?.let { responseHeaders["Content-Range"] = it }
                conn.getHeaderField("Accept-Ranges")?.let { responseHeaders["Accept-Ranges"] = it }
                conn.getHeaderField("ETag")?.let { responseHeaders["ETag"] = it }
                conn.getHeaderField("Last-Modified")?.let { responseHeaders["Last-Modified"] = it }
                val length = conn.contentLengthLong
                if (length >= 0) responseHeaders["Content-Length"] = length.toString()
                writeResponse(out, code, reason(code, conn.responseMessage), responseHeaders, body)
                Diag.count("player.relay")
                if (code >= 400) {
                    Diag.important(
                        "relay",
                        "upstream HTTP $code for ${Diag.safeUrl(ticket.upstream)}"
                    )
                }
            } catch (e: Exception) {
                Diag.important("relay", "request failed: ${e.javaClass.simpleName}: ${e.message}")
                runCatching {
                    writeResponse(
                        socket.getOutputStream(), 502, "Bad Gateway",
                        mapOf("Content-Type" to "text/plain", "Content-Length" to "0"),
                        null
                    )
                }
            } finally {
                runCatching { upstream?.disconnect() }
            }
        }
    }

    /**
     * Headers that make the loopback relay usable from a page served over
     * https. `Access-Control-Allow-Private-Network` answers Chromium's
     * Private Network Access check for a public origin reaching 127.0.0.1;
     * the native media stack ignores all of them.
     */
    private fun corsHeaders(requestedHeaders: String? = null): MutableMap<String, String> {
        val h = HashMap<String, String>()
        h["Access-Control-Allow-Origin"] = "*"
        h["Access-Control-Allow-Methods"] = "GET, HEAD, OPTIONS"
        h["Access-Control-Allow-Headers"] =
            requestedHeaders?.takeIf { it.isNotBlank() } ?: "Range, Origin, Accept, Content-Type"
        h["Access-Control-Expose-Headers"] =
            "Content-Range, Content-Length, Accept-Ranges, ETag, Last-Modified"
        h["Access-Control-Allow-Private-Network"] = "true"
        h["Access-Control-Max-Age"] = "600"
        h["Timing-Allow-Origin"] = "*"
        h["Vary"] = "Origin"
        return h
    }

    private fun writeResponse(
        out: OutputStream,
        code: Int,
        reason: String,
        headers: Map<String, String>,
        body: java.io.InputStream?
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        for ((name, value) in headers) {
            sb.append(name).append(": ").append(value).append("\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (body != null) {
            body.use { input ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                }
            }
        }
        out.flush()
    }

    private fun reason(code: Int, upstream: String?): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        404 -> "Not Found"
        416 -> "Range Not Satisfiable"
        500 -> "Internal Server Error"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        else -> upstream?.takeIf { it.isNotBlank() } ?: "Upstream"
    }

    private fun guessType(url: String): String {
        val path = url.substringBefore('?').lowercase()
        return when {
            path.endsWith(".mp4") || path.endsWith(".m4v") -> "video/mp4"
            path.endsWith(".webm") -> "video/webm"
            path.endsWith(".mov") -> "video/quicktime"
            path.endsWith(".mp3") -> "audio/mpeg"
            path.endsWith(".m3u8") -> "application/vnd.apple.mpegurl"
            else -> "application/octet-stream"
        }
    }
}
