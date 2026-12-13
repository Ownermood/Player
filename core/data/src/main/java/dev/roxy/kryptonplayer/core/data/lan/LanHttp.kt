package dev.roxy.kryptonplayer.core.data.lan

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/**
 * Minimal HTTP/1.1 client for talking to DLNA devices on the local network.
 * A plain socket is used because the app blocks cleartext HttpURLConnection
 * traffic, and LAN devices only speak plain http.
 */
object LanHttp {
    private const val MAX_BODY = 8 * 1024 * 1024

    fun request(url: String, method: String = "GET", headers: Map<String, String> = emptyMap(), body: ByteArray? = null): String {
        val uri = URI(url)
        require(uri.scheme.equals("http", ignoreCase = true)) { "Only http" }
        val host = uri.host ?: error("No host")
        val port = if (uri.port > 0) uri.port else 80
        val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 5000)
            socket.soTimeout = 8000
            val sb = StringBuilder()
            sb.append("$method $path HTTP/1.1\r\n")
            sb.append("Host: $host:$port\r\n")
            sb.append("Connection: close\r\n")
            sb.append("User-Agent: VillanPlayer/1.0 UPnP/1.0\r\n")
            headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
            if (body != null) sb.append("Content-Length: ${body.size}\r\n")
            sb.append("\r\n")
            val out = socket.getOutputStream()
            out.write(sb.toString().toByteArray(Charsets.UTF_8))
            body?.let { out.write(it) }
            out.flush()
            val input = BufferedInputStream(socket.getInputStream())
            val status = readLine(input) ?: error("No response")
            val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            val respHeaders = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) respHeaders[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            }
            val bytes = when {
                respHeaders["transfer-encoding"]?.contains("chunked", true) == true -> readChunked(input)
                respHeaders["content-length"]?.toIntOrNull() != null ->
                    readFixed(input, respHeaders["content-length"]!!.toInt().coerceAtMost(MAX_BODY))
                else -> readAll(input)
            }
            if (code !in 200..299) error("HTTP $code")
            return String(bytes, Charsets.UTF_8)
        }
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (c == '\n'.code) return buf.toString("UTF-8").trimEnd('\r')
            buf.write(c)
            if (buf.size() > 16 * 1024) error("Header too long")
        }
    }

    private fun readFixed(input: InputStream, length: Int): ByteArray {
        val data = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(data, read, length - read)
            if (n < 0) break
            read += n
        }
        return if (read == length) data else data.copyOf(read)
    }

    private fun readAll(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_BODY) break
        }
        return out.toByteArray()
    }

    private fun readChunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(input) ?: break
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size == 0) break
            out.write(readFixed(input, size))
            readLine(input)
            if (out.size() > MAX_BODY) break
        }
        return out.toByteArray()
    }
}
