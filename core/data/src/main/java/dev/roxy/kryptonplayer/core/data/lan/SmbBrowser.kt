package dev.roxy.kryptonplayer.core.data.lan

import android.content.Context
import android.net.Uri
import android.util.Log
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.hierynomus.security.bc.BCSecurityProvider
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Where an smb:// address points: host, share and the path inside the share. */
data class SmbLocation(
    val host: String,
    val port: Int,
    val share: String,
    /** Path inside the share with '/' separators, no leading slash. Empty = share root. */
    val path: String,
    val user: String?,
    val password: String?,
) {
    /** Address without any password, safe for history and play links. */
    fun publicUrl(): String {
        val portPart = if (port != 445 && port > 0) ":$port" else ""
        val pathPart = if (path.isEmpty()) "" else "/" + path.split('/').joinToString("/") { Uri.encode(it) }
        return "smb://$host$portPart/${Uri.encode(share)}$pathPart"
    }

    val smbPath: String get() = path.replace('/', '\\')

    companion object {
        fun parse(raw: String): SmbLocation? {
            var text = raw.trim()
            if (text.startsWith("\\\\")) text = "smb:" + text.replace('\\', '/')
            if (!text.contains("://")) text = "smb://$text"
            val uri = runCatching { Uri.parse(text) }.getOrNull() ?: return null
            if (!uri.scheme.equals("smb", ignoreCase = true)) return null
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
            val segments = uri.pathSegments.filter { it.isNotBlank() }
            val userInfo = uri.userInfo
            val user = userInfo?.substringBefore(':')?.takeIf { it.isNotBlank() }
            val pass = userInfo?.takeIf { ':' in it }?.substringAfter(':')
            return SmbLocation(
                host = host,
                port = if (uri.port > 0) uri.port else 445,
                share = segments.firstOrNull().orEmpty(),
                path = segments.drop(1).joinToString("/"),
                user = user,
                password = pass,
            )
        }
    }
}

/** Lists folders and opens files on Windows / NAS shared folders (SMB 2/3). */
object SmbBrowser {
    private const val TAG = "VillanSmb"

    private val client: SMBClient by lazy {
        val config = SmbConfig.builder()
            .withSecurityProvider(BCSecurityProvider())
            .withMultiProtocolNegotiate(true)
            .withTimeout(20, TimeUnit.SECONDS)
            .withSoTimeout(45, TimeUnit.SECONDS)
            .build()
        SMBClient(config)
    }

    private val sessions = ConcurrentHashMap<String, Session>()

    class SmbException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private fun sessionFor(context: Context, loc: SmbLocation): Session {
        val stored = SmbCredentialsStore.get(context, loc.host)
        val user = loc.user ?: stored?.user.orEmpty()
        val pass = loc.password ?: stored?.password.orEmpty()
        val domain = stored?.domain.orEmpty()
        val key = "${loc.host.lowercase()}:${loc.port}:$user"
        sessions[key]?.let { existing ->
            if (runCatching { existing.connection.isConnected }.getOrDefault(false)) return existing
            sessions.remove(key)
        }
        val connection = try {
            client.connect(loc.host, loc.port)
        } catch (t: Throwable) {
            throw SmbException("Can't reach ${loc.host}. Check the address and that the PC is on the same Wi-Fi.", t)
        }
        val attempts = if (user.isNotBlank()) {
            listOf(AuthenticationContext(user, pass.toCharArray(), domain))
        } else {
            listOf(AuthenticationContext.guest(), AuthenticationContext.anonymous())
        }
        var lastError: Throwable? = null
        for (auth in attempts) {
            try {
                val session = connection.authenticate(auth)
                sessions[key] = session
                return session
            } catch (t: Throwable) {
                lastError = t
            }
        }
        runCatching { connection.close() }
        throw SmbException(
            if (user.isBlank()) "This share needs a username and password." else "Wrong username or password.",
            lastError,
        )
    }

    private fun shareFor(context: Context, loc: SmbLocation): DiskShare {
        if (loc.share.isBlank()) throw SmbException("Add the shared folder name, e.g. smb://192.168.1.5/Movies")
        val session = sessionFor(context, loc)
        return try {
            session.connectShare(loc.share) as? DiskShare
                ?: throw SmbException("\"${loc.share}\" is not a file share.")
        } catch (e: SmbException) {
            throw e
        } catch (t: Throwable) {
            throw SmbException("Can't open the shared folder \"${loc.share}\".", t)
        }
    }

    /** Folders first, then videos, both A to Z. Blocking: call off the main thread. */
    fun list(context: Context, address: String): List<LanEntry> {
        val loc = SmbLocation.parse(address) ?: throw SmbException("Enter an address like smb://192.168.1.5/Movies")
        val share = shareFor(context, loc)
        val rows = try {
            share.list(loc.smbPath)
        } catch (t: Throwable) {
            Log.w(TAG, "list failed", t)
            throw SmbException("Can't open this folder.", t)
        }
        return rows.asSequence()
            .filter { it.fileName != "." && it.fileName != ".." }
            .filter { (it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value) == 0L }
            .mapNotNull { info ->
                val isDir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
                if (!isDir && !isLanVideoName(info.fileName)) return@mapNotNull null
                val childPath = if (loc.path.isEmpty()) info.fileName else "${loc.path}/${info.fileName}"
                LanEntry(
                    name = info.fileName,
                    target = loc.copy(path = childPath, user = null, password = null).publicUrl(),
                    isFolder = isDir,
                    sizeBytes = if (isDir) -1L else info.endOfFile,
                )
            }
            .sortedWith(compareBy<LanEntry>({ !it.isFolder }, { it.name.lowercase() }))
            .toList()
    }

    /** Opens a file for reading. Blocking: call off the main thread. */
    fun openRead(context: Context, address: String): Pair<File, Long> {
        val loc = SmbLocation.parse(address) ?: throw SmbException("Bad address")
        val share = shareFor(context, loc)
        val file = share.openFile(
            loc.smbPath,
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null,
        )
        val size = runCatching { file.fileInformation.standardInformation.endOfFile }.getOrDefault(-1L)
        return file to size
    }
}
