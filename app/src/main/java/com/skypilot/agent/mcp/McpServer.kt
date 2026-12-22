package com.skypilot.agent.mcp

import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A very small web server for [McpProtocol] (Streamable HTTP, one JSON answer per request). It listens on the phone itself
 * only; a computer reaches it through `adb forward`. Every request needs the token, because other apps on the phone can reach
 * this address too, and requests that come from a web page are refused.
 */
class McpServer(private val port: Int, private val token: String, private val protocol: McpProtocol) {
    private var socket: ServerSocket? = null
    private val workers = ThreadPoolExecutor(0, 6, 30, TimeUnit.SECONDS, SynchronousQueue())

    val address: Int get() = socket?.localPort ?: 0

    @Throws(IOException::class)
    fun start() {
        val server = ServerSocket(port, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        socket = server
        Thread({
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: SocketException) { break } catch (_: IOException) { continue }
                try {
                    workers.execute { client.use(::serve) }
                } catch (_: RejectedExecutionException) {
                    client.close()
                }
            }
        }, "skypilot-mcp").start()
    }

    fun stop() {
        socket?.close()
        workers.shutdownNow()
    }

    private fun serve(client: Socket) {
        client.soTimeout = IDLE_MS
        val input = BufferedInputStream(client.getInputStream())
        try {
            while (true) {
                val request = read(input, client) ?: return
                val (status, body) = answer(request)
                val bytes = body.toByteArray()
                val extra = if (status.startsWith("401")) "WWW-Authenticate: Bearer\r\n" else ""
                client.getOutputStream().apply {
                    write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\n$extra\r\n".toByteArray())
                    write(bytes)
                    flush()
                }
                if (!status.startsWith("2")) return
            }
        } catch (_: IOException) {
            // the other side went away
        }
    }

    private class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private fun answer(r: Request): Pair<String, String> {
        val host = r.headers["host"].orEmpty().substringBeforeLast(':').ifEmpty { r.headers["host"].orEmpty() }
        val origin = r.headers["origin"]
        return when {
            // A web page can make the browser call 127.0.0.1, directly or through a name that points here.
            host !in LOCAL_NAMES || origin != null -> "403 Forbidden" to ""
            !isAllowed(r.headers["authorization"]) -> "401 Unauthorized" to ""
            r.path.substringBefore('?') != "/mcp" -> "404 Not Found" to ""
            r.method != "POST" -> "405 Method Not Allowed" to ""
            else -> runBlocking { protocol.handle(r.body) }?.let { "200 OK" to it.toString() } ?: ("202 Accepted" to "")
        }
    }

    private fun isAllowed(header: String?): Boolean {
        if (header == null || !header.startsWith("Bearer ", ignoreCase = true)) return false
        return MessageDigest.isEqual(header.substring(7).trim().toByteArray(), token.toByteArray())
    }

    private fun read(input: InputStream, client: Socket): Request? {
        val first = line(input) ?: return null
        val parts = first.split(' ')
        if (parts.size < 3) return null
        val headers = HashMap<String, String>()
        while (true) {
            val line = line(input) ?: return null
            if (line.isEmpty()) break
            if (headers.size > 60) throw IOException("too many headers")
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length !in 0..MAX_BODY || headers.containsKey("transfer-encoding")) throw IOException("unsupported body")
        if (headers["expect"].equals("100-continue", ignoreCase = true)) {
            client.getOutputStream().apply { write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); flush() }
        }
        val body = ByteArray(length)
        var got = 0
        while (got < length) {
            val n = input.read(body, got, length - got)
            if (n < 0) return null
            got += n
        }
        return Request(parts[0], parts[1], headers, String(body))
    }

    private fun line(input: InputStream): String? {
        val text = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) return text.toString().trimEnd('\r')
            if (text.length > 8_000) throw IOException("line too long")
            text.append(c.toChar())
        }
    }

    companion object {
        const val PORT = 8765
        private const val MAX_BODY = 1_000_000
        private const val IDLE_MS = 60_000
        private val LOCAL_NAMES = setOf("127.0.0.1", "localhost")
    }
}
