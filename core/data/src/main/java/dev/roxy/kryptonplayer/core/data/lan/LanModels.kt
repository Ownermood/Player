package dev.roxy.kryptonplayer.core.data.lan

/** One row in the network browser: a folder to open or a video to play. */
data class LanEntry(
    val name: String,
    /** For SMB: smb://host/share/path. For DLNA folders: the container id. For DLNA videos: the http media URL. */
    val target: String,
    val isFolder: Boolean,
    val sizeBytes: Long = -1L,
)

/** A DLNA / UPnP media server found on the local network. */
data class DlnaServer(
    val name: String,
    val controlUrl: String,
)

internal val LAN_VIDEO_EXTENSIONS = setOf(
    "mp4", "mkv", "mov", "webm", "avi", "flv", "wmv", "m4v", "3gp", "3gpp", "3g2", "ts", "m2ts", "mts",
    "mpg", "mpeg", "m2v", "vob", "ogv", "ogm", "mxf", "rmvb", "rm", "asf", "f4v", "divx", "xvid",
    "dv", "wtv", "mk3d", "m3u8", "mpd",
)

internal fun isLanVideoName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in LAN_VIDEO_EXTENSIONS
