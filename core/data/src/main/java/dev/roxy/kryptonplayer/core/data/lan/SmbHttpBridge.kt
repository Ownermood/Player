package dev.roxy.kryptonplayer.core.data.lan

import android.content.Context
import android.net.Uri
import android.util.Log
import com.hierynomus.smbj.share.File
import fi.iki.elonen.NanoHTTPD
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Serves smb:// files to the player as http://127.0.0.1 with byte ranges, so
 * mpv can play and seek them. Only listens on the loopback address.
 */
object SmbHttpBridge {
    private const val TAG = "VillanSmb"

    @Volatile private var server: Server? = null
    private val tokens = ConcurrentHashMap<String, String>()
    private val byUrl = ConcurrentHashMap<String, String>()

    fun isSmb(uri: String): Boolean = uri.trim().lowercase().startsWith("smb://")

    /** Returns a loopback http URL for [smbUrl]. Credentials in the URL are moved to private storage. */
    @Synchronized
    fun urlFor(context: Context, smbUrl: String): String {
        val appContext = context.applicationContext
        val loc = SmbLocation.parse(smbUrl) ?: return smbUrl
        if (loc.user != null) {
            SmbCredentialsStore.save(appContext, loc.host, loc.user, loc.password.orEmpty())
        }
        val clean = loc.copy(user = null, password = null).publicUrl()
        val running = server?.takeIf { it.isAlive } ?: Server(appContext).also { created ->
            // Start off the calling thread: some callers hold the player's main-thread lock.
            var startError: Throwable? = null
            val starter = Thread {
                try {
                    created.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
                } catch (t: Throwable) {
                    startError = t
                }
            }
            starter.start()
            starter.join(5000)
            startError?.let { Log.e(TAG, "bridge start failed", it); throw it }
            server = created
        }
        Log.i(TAG, "bridge ready on port ${running.listeningPort}")
        val token = byUrl.getOrPut(clean) { UUID.randomUUID().toString().replace("-", "") }
        tokens[token] = clean
        val name = loc.path.substringAfterLast('/').ifBlank { "video" }
        return "http://127.0.0.1:${running.listeningPort}/smb/$token/${Uri.encode(name)}"
    }

    private class Server(private val context: Context) : NanoHTTPD("127.0.0.1", 0) {
        override fun serve(session: IHTTPSession): Response {
            val parts = session.uri.trim('/').split('/')
            if (parts.size < 2 || parts[0] != "smb") return notFound()
            val smbUrl = tokens[parts[1]] ?: return notFound()
            if (session.method != Method.GET && session.method != Method.HEAD) {
                return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "")
            }
            val (file, size) = try {
                SmbBrowser.openRead(context, smbUrl)
            } catch (t: Throwable) {
                Log.w(TAG, "open failed", t)
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, t.message ?: "SMB error")
            }
            val mime = guessMime(smbUrl)
            val range = session.headers["range"]
            var start = 0L
            var end = if (size > 0) size - 1 else Long.MAX_VALUE
            var partial = false
            if (range != null && range.startsWith("bytes=") && size > 0) {
                val spec = range.removePrefix("bytes=").substringBefore(',').trim()
                val from = spec.substringBefore('-').trim()
                val to = spec.substringAfter('-').trim()
                if (from.isEmpty()) {
                    val suffix = to.toLongOrNull() ?: 0L
                    start = (size - suffix).coerceAtLeast(0L)
                } else {
                    start = from.toLongOrNull() ?: 0L
                    to.toLongOrNull()?.let { end = it.coerceAtMost(size - 1) }
                }
                if (start >= size) {
                    runCatching { file.close() }
                    return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "").apply {
                        addHeader("Content-Range", "bytes */$size")
                    }
                }
                partial = true
            }
            val length = if (size > 0) end - start + 1 else -1L
            if (session.method == Method.HEAD) {
                runCatching { file.close() }
                return newFixedLengthResponse(Response.Status.OK, mime, "").apply {
                    addHeader("Accept-Ranges", "bytes")
                    if (size > 0) addHeader("Content-Length", size.toString())
                }
            }
            val stream = SmbRangeStream(file, start, end)
            val status = if (partial) Response.Status.PARTIAL_CONTENT else Response.Status.OK
            val response = if (length >= 0) {
                newFixedLengthResponse(status, mime, stream, length)
            } else {
                newChunkedResponse(status, mime, stream)
            }
            response.addHeader("Accept-Ranges", "bytes")
            if (partial) response.addHeader("Content-Range", "bytes $start-$end/$size")
            return response
        }

        private fun notFound() = newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
    }

    private class SmbRangeStream(
        private val file: File,
        startOffset: Long,
        private val endInclusive: Long,
    ) : InputStream() {
        private var position = startOffset
        private val single = ByteArray(1)

        override fun read(): Int = if (read(single, 0, 1) <= 0) -1 else single[0].toInt() and 0xFF

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (position > endInclusive) return -1
            val want = minOf(len.toLong(), endInclusive - position + 1, 1L shl 20).toInt()
            val n = file.read(b, position, off, want)
            if (n <= 0) return -1
            position += n
            return n
        }

        override fun close() {
            runCatching { file.close() }
        }
    }

    private fun guessMime(url: String): String = when (url.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4v", "f4v" -> "video/mp4"
        "mkv", "mk3d" -> "video/x-matroska"
        "webm" -> "video/webm"
        "avi", "divx", "xvid" -> "video/x-msvideo"
        "mov" -> "video/quicktime"
        "ts", "m2ts", "mts" -> "video/mp2t"
        "wmv", "asf" -> "video/x-ms-wmv"
        "flv" -> "video/x-flv"
        "mpg", "mpeg", "m2v", "vob" -> "video/mpeg"
        "ogv", "ogm" -> "video/ogg"
        else -> "application/octet-stream"
    }
}
