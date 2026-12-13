package dev.roxy.kryptonplayer.core.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.roxy.kryptonplayer.core.ui.designsystem.NextIcons
import dev.roxy.kryptonplayer.core.ui.liquidglass.PlatformBackdrop
import org.json.JSONArray

private val STREAM_SCHEMES = buildList {
    addAll(listOf("https://", "http://", "rtsp://", "rtmp://", "udp://", "rtp://", "mms://", "ftp://", "smb://"))
    if (dev.roxy.kryptonplayer.core.model.FeatureFlags.TELEGRAM_CLOUD_ENABLED) add("tdlib://")
}
private val STREAM_ACCENT = Color(0xFF38BDF8)

private data class NetworkStreamDescriptor(
    val badge: String,
    val description: String,
    val isPlayable: Boolean,
)

/**
 * Mochy-styled glass Network Stream button replacing the plain link icon.
 * Displays the broadcast-play icon cleanly without status badge clutter.
 */
@Composable
fun MochyNetworkStreamButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    contentDescription: String = "Open network stream",
    backdrop: PlatformBackdrop? = null,
) {
    LiquidGlassIconButton(
        onClick = onClick,
        modifier = modifier,
        size = size,
        backdrop = backdrop,
    ) {
        Icon(
            painter = painterResource(id = NextIcons.NetworkStreamCustom),
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * VLC-inspired Mochy bottom sheet for network stream playback:
 * - Clipboard URL auto-detection + one-tap paste / play
 * - Protocol quick-fill chips (`https://`, `rtsp://`, `rtmp://`, `http://`, `udp://`, `tdlib://`)
 * - Live container/protocol detection badge (`HLS`, `DASH`, `RTSP`, `MKV`, etc.)
 * - Persistent Recent Streams history with 1-tap replay, remove, and clear controls
 */
@Composable
fun MochyNetworkStreamSheet(
    onDismiss: () -> Unit,
    onPlayStream: (String) -> Unit,
    initialUrl: String = "",
) {
    val context = LocalContext.current
    var url by rememberSaveable(initialUrl) { mutableStateOf(initialUrl) }
    var clipboardUrl by remember { mutableStateOf<String?>(null) }
    var recentUrls by remember { mutableStateOf(NetworkStreamHistoryStore.load(context)) }

    LaunchedEffect(Unit) {
        clipboardUrl = readClipboardStreamUrl(context)
    }

    val descriptor = remember(url) { detectNetworkStreamInfo(url) }
    val showClipboardSuggestion = clipboardUrl != null && !clipboardUrl.equals(url.trim(), ignoreCase = true)

    var showNetworkBrowser by remember { mutableStateOf(false) }
    var drmExpanded by rememberSaveable { mutableStateOf(false) }
    var drmType by rememberSaveable { mutableStateOf(DRM_NONE) }
    var drmLicense by rememberSaveable { mutableStateOf("") }
    var drmHeaders by rememberSaveable { mutableStateOf("") }

    fun launchStream(raw: String) {
        val cleaned = stripSmbPassword(context, normalizeStreamInput(raw))
        if (!detectNetworkStreamInfo(cleaned).isPlayable) {
            Toast.makeText(context, "Enter a valid stream URL", Toast.LENGTH_SHORT).show()
            return
        }
        if (drmType != DRM_NONE) {
            // Licensed DRM stream: hand the user's license address / keys to the separate DRM player.
            val base = dev.roxy.kryptonplayer.core.data.lan.DrmSpec.fromLicenseValue(drmType, drmLicense)
            val spec = base.copy(
                licenseHeaders = base.licenseHeaders + dev.roxy.kryptonplayer.core.data.lan.DrmSpec.parseHeaderString(drmHeaders),
            )
            if (!spec.isUsable) {
                Toast.makeText(
                    context,
                    if (drmType == DRM_WIDEVINE) "Enter the license server address" else "Enter kid:key pairs or a license address",
                    Toast.LENGTH_SHORT,
                ).show()
                return
            }
            if (!cleaned.startsWith("https://", ignoreCase = true)) {
                Toast.makeText(context, "DRM streams need an https:// address", Toast.LENGTH_SHORT).show()
                return
            }
            recentUrls = NetworkStreamHistoryStore.record(context, cleaned)
            onDismiss()
            context.startActivity(
                dev.roxy.kryptonplayer.core.data.lan.DrmLaunch.intent(context, cleaned, spec, extractStreamLabel(cleaned))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        recentUrls = NetworkStreamHistoryStore.record(context, cleaned)
        onDismiss()
        onPlayStream(cleaned)
    }

    MochiActionBottomSheet(onDismissRequest = onDismiss) {
        MochiActionSheetHeader(
            title = "Network Stream",
            subtitle = descriptor.description,
            leading = {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    STREAM_ACCENT.copy(alpha = 0.20f),
                                    MochiTokens.ElevatedSurface,
                                ),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(id = NextIcons.NetworkStreamCustom),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(23.dp),
                    )
                }
            },
            trailing = if (url.isNotBlank()) {
                {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = STREAM_ACCENT.copy(alpha = 0.16f),
                        border = BorderStroke(0.6.dp, STREAM_ACCENT.copy(alpha = 0.40f)),
                    ) {
                        Text(
                            text = descriptor.badge,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            } else {
                null
            },
        )

        AnimatedVisibility(visible = showClipboardSuggestion) {
            val detected = clipboardUrl.orEmpty()
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MochiTokens.ElevatedSurface,
                border = BorderStroke(0.75.dp, STREAM_ACCENT.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            url = detected
                            clipboardUrl = null
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(STREAM_ACCENT.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = NextIcons.Copy,
                            contentDescription = null,
                            tint = STREAM_ACCENT,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Link detected in clipboard",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                        Text(
                            text = detected,
                            fontSize = 11.sp,
                            color = MochiTokens.SubtleText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Surface(
                        onClick = {
                            url = detected
                            clipboardUrl = null
                        },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.14f),
                    ) {
                        Text(
                            text = "Paste",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                    Surface(
                        onClick = { launchStream(detected) },
                        shape = CircleShape,
                        color = Color.White,
                    ) {
                        Icon(
                            imageVector = NextIcons.Play,
                            contentDescription = "Play clipboard stream",
                            tint = Color.Black,
                            modifier = Modifier
                                .padding(6.dp)
                                .size(15.dp),
                        )
                    }
                }
            }
        }

        // VLC Protocol Quick-Fill Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            STREAM_SCHEMES.forEach { scheme ->
                val active = url.trim().lowercase().startsWith(scheme)
                Surface(
                    onClick = { url = applySchemeToUrl(url, scheme) },
                    shape = CircleShape,
                    color = if (active) Color.White else MochiTokens.CardSurface,
                    border = BorderStroke(
                        0.6.dp,
                        if (active) Color.White else MochiTokens.HairlineBorder,
                    ),
                    modifier = Modifier.bouncyPress(),
                ) {
                    Text(
                        text = scheme.removeSuffix("://"),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (active) Color.Black else Color.White.copy(alpha = 0.84f),
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // URL Input Field
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 3,
            placeholder = {
                Text(
                    text = "https://example.com/stream.m3u8",
                    color = MochiTokens.SubtleText,
                )
            },
            trailingIcon = {
                if (url.isNotEmpty()) {
                    IconButton(onClick = { url = "" }) {
                        Icon(
                            imageVector = NextIcons.Close,
                            contentDescription = "Clear URL",
                            tint = MochiTokens.SubtleText,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                } else {
                    Text(
                        text = "Paste",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = STREAM_ACCENT,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                val pasted = readClipboardText(context)
                                if (pasted.isNullOrBlank()) {
                                    Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                } else {
                                    url = pasted
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(
                onGo = {
                    if (descriptor.isPlayable) launchStream(url)
                },
            ),
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MochiTokens.CardSurface,
                unfocusedContainerColor = MochiTokens.CardSurface,
                focusedBorderColor = Color.White.copy(alpha = 0.72f),
                unfocusedBorderColor = MochiTokens.HairlineBorder,
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                cursorColor = Color.White,
            ),
        )

        DrmOptionsSection(
            expanded = drmExpanded,
            onToggle = { drmExpanded = !drmExpanded },
            type = drmType,
            onType = { drmType = it },
            license = drmLicense,
            onLicense = { drmLicense = it },
            headers = drmHeaders,
            onHeaders = { drmHeaders = it },
        )

        // Primary Mochy Play Button + Copy / Share Utility Pills
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val playEnabled = descriptor.isPlayable
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(CircleShape)
                    .background(if (playEnabled) Color.White else MochiTokens.ElevatedSurface)
                    .bouncyPress()
                    .clickable(enabled = playEnabled) { launchStream(url) },
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = NextIcons.Play,
                        contentDescription = null,
                        tint = if (playEnabled) Color.Black else MochiTokens.SubtleText,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Play Stream",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (playEnabled) Color.Black else MochiTokens.SubtleText,
                    )
                }
            }

            if (playEnabled) {
                Surface(
                    onClick = {
                        copyTextToClipboard(context, normalizeStreamInput(url))
                        Toast.makeText(context, "Stream URL copied", Toast.LENGTH_SHORT).show()
                    },
                    shape = CircleShape,
                    color = MochiTokens.CardSurface,
                    border = BorderStroke(0.6.dp, MochiTokens.HairlineBorder),
                    modifier = Modifier
                        .size(46.dp)
                        .bouncyPress(),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = NextIcons.Copy,
                            contentDescription = "Copy URL",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Surface(
                    onClick = {
                        shareStreamUrl(context, normalizeStreamInput(url))
                    },
                    shape = CircleShape,
                    color = MochiTokens.CardSurface,
                    border = BorderStroke(0.6.dp, MochiTokens.HairlineBorder),
                    modifier = Modifier
                        .size(46.dp)
                        .bouncyPress(),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = NextIcons.Share,
                            contentDescription = "Share URL",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        // Browse PC / NAS shared folders (SMB) and media servers (DLNA), plus a small "open in browser" button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        Surface(
            onClick = { showNetworkBrowser = true },
            shape = RoundedCornerShape(14.dp),
            color = MochiTokens.CardSurface,
            border = BorderStroke(0.6.dp, MochiTokens.HairlineBorder),
            modifier = Modifier
                .weight(1f)
                .bouncyPress(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = NextIcons.Folder,
                    contentDescription = null,
                    tint = STREAM_ACCENT,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Browse network",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    Text(
                        text = "PC / NAS shared folders (SMB) and media servers (DLNA)",
                        fontSize = 11.sp,
                        color = MochiTokens.SubtleText,
                    )
                }
            }
        }
        Surface(
            onClick = {
                val typed = url.trim()
                onDismiss()
                dev.roxy.kryptonplayer.core.data.browser.BrowserLaunch.open(
                    context,
                    typed.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) },
                )
            },
            shape = RoundedCornerShape(14.dp),
            color = MochiTokens.CardSurface,
            border = BorderStroke(0.6.dp, MochiTokens.HairlineBorder),
            modifier = Modifier
                .size(58.dp)
                .bouncyPress(),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = androidx.compose.material.icons.Icons.Rounded.Public,
                    contentDescription = "Open in browser",
                    tint = STREAM_ACCENT,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        }

        if (showNetworkBrowser) {
            MochyNetworkBrowserSheet(
                onDismiss = { showNetworkBrowser = false },
                onPlay = { target ->
                    showNetworkBrowser = false
                    onDismiss()
                    onPlayStream(target)
                },
            )
        }

        // VLC-style Persistent Recent Streams History
        if (recentUrls.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, start = 4.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = NextIcons.History,
                        contentDescription = null,
                        tint = MochiTokens.SubtleText,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "Recent Streams",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White.copy(alpha = 0.85f),
                    )
                }
                Text(
                    text = "Clear all",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MochiTokens.SubtleText,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            NetworkStreamHistoryStore.clear(context)
                            recentUrls = emptyList()
                        }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }

            recentUrls.forEach { historyItem ->
                val info = remember(historyItem) { detectNetworkStreamInfo(historyItem) }
                val label = remember(historyItem) { extractStreamLabel(historyItem) }

                Surface(
                    onClick = { url = historyItem },
                    shape = RoundedCornerShape(14.dp),
                    color = MochiTokens.CardSurface,
                    border = BorderStroke(0.6.dp, MochiTokens.HairlineBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(7.dp),
                            color = MochiTokens.ElevatedSurface,
                        ) {
                            Text(
                                text = info.badge,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = STREAM_ACCENT,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = historyItem,
                                fontSize = 11.sp,
                                color = MochiTokens.SubtleText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        IconButton(
                            onClick = { launchStream(historyItem) },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                imageVector = NextIcons.Play,
                                contentDescription = "Play recent stream",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        IconButton(
                            onClick = { recentUrls = NetworkStreamHistoryStore.remove(context, historyItem) },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                imageVector = NextIcons.Close,
                                contentDescription = "Remove from history",
                                tint = MochiTokens.SubtleText,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private object NetworkStreamHistoryStore {
    private const val PREFS_NAME = "krypton_network_streams"
    private const val KEY_HISTORY = "recent_urls"
    private const val MAX_ITEMS = 10

    fun load(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optString(i).trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun record(context: Context, url: String): List<String> {
        val cleaned = url.trim()
        if (cleaned.isEmpty()) return load(context)
        val updated = (listOf(cleaned) + load(context).filterNot { it == cleaned }).take(MAX_ITEMS)
        save(context, updated)
        return updated
    }

    fun remove(context: Context, url: String): List<String> {
        val updated = load(context).filterNot { it == url }
        save(context, updated)
        return updated
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_HISTORY)
            .apply()
    }

    private fun save(context: Context, items: List<String>) {
        val array = JSONArray()
        items.forEach { array.put(it) }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY, array.toString())
            .apply()
    }
}

private fun normalizeStreamInput(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return if ("://" in trimmed) trimmed else "https://$trimmed"
}

private fun applySchemeToUrl(current: String, newScheme: String): String {
    val trimmed = current.trim()
    if (trimmed.isEmpty()) return newScheme
    val idx = trimmed.indexOf("://")
    return if (idx >= 0) {
        newScheme + trimmed.substring(idx + 3)
    } else {
        newScheme + trimmed
    }
}

private fun detectNetworkStreamInfo(raw: String): NetworkStreamDescriptor {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        return NetworkStreamDescriptor(
            badge = "STREAM",
            description = "HTTP · HLS · DASH · RTSP · RTMP",
            isPlayable = false,
        )
    }
    val lower = trimmed.lowercase()
    val hasSchemeOrHost = "://" in lower || (trimmed.contains('.') && !trimmed.contains(' '))
    val (badge, desc) = when {
        lower.startsWith("tdlib://") -> "TG" to "Telegram MTProto Stream"
        lower.contains(".m3u8") -> "HLS" to "HLS Live / Adaptive Stream (.m3u8)"
        lower.contains(".mpd") -> "DASH" to "MPEG-DASH Manifest (.mpd)"
        lower.startsWith("rtsp://") -> "RTSP" to "RTSP Live Network Feed"
        lower.startsWith("rtmp://") -> "RTMP" to "RTMP Live Broadcast"
        lower.startsWith("udp://") || lower.startsWith("rtp://") -> "UDP" to "UDP / RTP Multicast Stream"
        lower.startsWith("mms") -> "MMS" to "MMS Network Stream"
        lower.startsWith("ftp://") -> "FTP" to "FTP Server File"
        lower.startsWith("smb://") -> "SMB" to "PC / NAS Shared Folder File"
        lower.substringBefore('?').endsWith(".m3u") || lower.substringBefore('?').endsWith(".pls") -> "LIST" to "Channel Playlist (.m3u / .pls)"
        lower.contains(".mkv") -> "MKV" to "Matroska Video Stream (.mkv)"
        lower.contains(".mp4") -> "MP4" to "MP4 Direct Stream (.mp4)"
        lower.startsWith("http://") -> "HTTP" to "HTTP Direct Network Stream"
        lower.startsWith("https://") -> "HTTPS" to "HTTPS Secure Network Stream"
        else -> "URL" to "Direct Video or Playlist URL"
    }
    val parsed = runCatching { Uri.parse(normalizeStreamInput(trimmed)) }.getOrNull()
    val playable = hasSchemeOrHost && parsed != null && (!parsed.host.isNullOrBlank() || parsed.port > 0)
    return NetworkStreamDescriptor(badge = badge, description = desc, isPlayable = playable)
}

private fun extractStreamLabel(url: String): String {
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return url
    val lastSeg = uri.lastPathSegment?.takeIf { it.isNotBlank() && it != "/" }
    val host = uri.host?.takeIf { it.isNotBlank() }
    return when {
        lastSeg != null && host != null -> "$lastSeg • $host"
        lastSeg != null -> lastSeg
        host != null -> host
        else -> url
    }
}

private fun readClipboardText(context: Context): String? {
    return runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
    }.getOrNull()
}

private fun readClipboardStreamUrl(context: Context): String? {
    val text = readClipboardText(context)?.takeIf { it.isNotBlank() } ?: return null
    val lower = text.lowercase()
    val validPrefix = STREAM_SCHEMES.any { lower.startsWith(it) } || lower.startsWith("rtmps://") || lower.startsWith("mmsh://")
    return if (validPrefix && !text.contains('\n')) text else null
}

private fun copyTextToClipboard(context: Context, text: String) {
    runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Stream URL", text))
    }
}

private fun shareStreamUrl(context: Context, text: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, "Share stream URL"))
    }.onFailure {
        Toast.makeText(context, "Unable to share link", Toast.LENGTH_SHORT).show()
    }
}

/** Moves an smb:// password into private storage so history and play links never hold it. */
private fun stripSmbPassword(context: Context, url: String): String {
    if (!url.lowercase().startsWith("smb://")) return url
    val loc = dev.roxy.kryptonplayer.core.data.lan.SmbLocation.parse(url) ?: return url
    loc.user?.let { u ->
        dev.roxy.kryptonplayer.core.data.lan.SmbCredentialsStore.save(context, loc.host, u, loc.password.orEmpty())
    }
    return loc.copy(user = null, password = null).publicUrl()
}

private const val DRM_NONE = "none"
private const val DRM_WIDEVINE = "widevine"
private const val DRM_CLEARKEY = "clearkey"

/** Optional licensed-DRM fields: Widevine license server, or ClearKey kid:key pairs / license server. */
@Composable
private fun DrmOptionsSection(
    expanded: Boolean,
    onToggle: () -> Unit,
    type: String,
    onType: (String) -> Unit,
    license: String,
    onLicense: (String) -> Unit,
    headers: String,
    onHeaders: (String) -> Unit,
) {
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = MochiTokens.CardSurface,
        unfocusedContainerColor = MochiTokens.CardSurface,
        focusedBorderColor = Color.White.copy(alpha = 0.72f),
        unfocusedBorderColor = MochiTokens.HairlineBorder,
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        cursorColor = Color.White,
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onToggle)
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "DRM (optional)",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = when (type) {
                    DRM_WIDEVINE -> "Widevine"
                    DRM_CLEARKEY -> "ClearKey"
                    else -> "None"
                } + if (expanded) "  ▲" else "  ▼",
                fontSize = 12.sp,
                color = STREAM_ACCENT,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(DRM_NONE to "None", DRM_WIDEVINE to "Widevine", DRM_CLEARKEY to "ClearKey").forEach { (value, label) ->
                        val selected = type == value
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) Color.Black else Color.White,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (selected) Color.White else MochiTokens.CardSurface)
                                .border(0.6.dp, MochiTokens.HairlineBorder, CircleShape)
                                .clickable { onType(value) }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }
                if (type != DRM_NONE) {
                    OutlinedTextField(
                        value = license,
                        onValueChange = onLicense,
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3,
                        placeholder = {
                            Text(
                                text = if (type == DRM_WIDEVINE) "License server https://..." else "kid:key (hex) or license server https://...",
                                color = MochiTokens.SubtleText,
                                fontSize = 12.sp,
                            )
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                    )
                    OutlinedTextField(
                        value = headers,
                        onValueChange = onHeaders,
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 4,
                        placeholder = {
                            Text(
                                text = "License headers (optional), one per line: Name: value",
                                color = MochiTokens.SubtleText,
                                fontSize = 12.sp,
                            )
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                    )
                }
            }
        }
    }
}
