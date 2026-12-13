package dev.roxy.kryptonplayer.core.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.roxy.kryptonplayer.core.data.lan.DlnaBrowser
import dev.roxy.kryptonplayer.core.data.lan.DlnaServer
import dev.roxy.kryptonplayer.core.data.lan.LanEntry
import dev.roxy.kryptonplayer.core.data.lan.SmbBrowser
import dev.roxy.kryptonplayer.core.data.lan.SmbCredentialsStore
import dev.roxy.kryptonplayer.core.data.lan.SmbLocation
import dev.roxy.kryptonplayer.core.ui.designsystem.NextIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val BROWSE_ACCENT = Color(0xFF38BDF8)

private sealed interface BrowsePlace {
    val title: String

    data class Smb(val address: String, override val title: String) : BrowsePlace
    data class Dlna(val server: DlnaServer, val objectId: String, override val title: String) : BrowsePlace
}

/**
 * Lets the user browse PC / NAS shared folders (SMB) and DLNA media servers
 * on the same Wi-Fi, and play a video from them.
 */
@Composable
fun MochyNetworkBrowserSheet(
    onDismiss: () -> Unit,
    onPlay: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stack = remember { mutableStateListOf<BrowsePlace>() }

    var servers by remember { mutableStateOf<List<DlnaServer>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var scanCount by remember { mutableStateOf(0) }

    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var places by remember { mutableStateOf(SmbCredentialsStore.places(context)) }

    var entries by remember { mutableStateOf<List<LanEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(scanCount) {
        scanning = true
        servers = withContext(Dispatchers.IO) { runCatching { DlnaBrowser.discover(context) }.getOrDefault(emptyList()) }
        scanning = false
    }

    val current = stack.lastOrNull()
    LaunchedEffect(current) {
        val place = current ?: return@LaunchedEffect
        loading = true
        error = null
        entries = emptyList()
        val result = withContext(Dispatchers.IO) {
            runCatching {
                when (place) {
                    is BrowsePlace.Smb -> SmbBrowser.list(context, place.address)
                    is BrowsePlace.Dlna -> DlnaBrowser.browse(place.server, place.objectId)
                }
            }
        }
        loading = false
        result.onSuccess { entries = it }
            .onFailure { error = it.message ?: "Can't open this folder." }
    }

    fun openSmb(raw: String) {
        val loc = SmbLocation.parse(raw)
        if (loc == null) {
            error = "Enter an address like smb://192.168.1.5/Movies"
            return
        }
        if (user.isNotBlank() || password.isNotBlank()) {
            SmbCredentialsStore.save(context, loc.host, user.trim(), password)
        } else {
            loc.user?.let { u -> SmbCredentialsStore.save(context, loc.host, u, loc.password.orEmpty()) }
        }
        val clean = loc.copy(user = null, password = null).publicUrl()
        SmbCredentialsStore.rememberPlace(context, clean)
        places = SmbCredentialsStore.places(context)
        password = ""
        stack.add(BrowsePlace.Smb(clean, if (loc.share.isBlank()) loc.host else loc.share))
    }

    MochiActionBottomSheet(onDismissRequest = onDismiss) {
        MochiActionSheetHeader(
            title = current?.title ?: "Browse network",
            subtitle = if (current == null) "Same Wi-Fi as your PC, NAS or TV" else null,
            trailing = if (current != null) {
                {
                    IconButton(onClick = { stack.removeAt(stack.lastIndex) }) {
                        Icon(NextIcons.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                }
            } else {
                null
            },
        )

        if (current == null) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    SectionTitle(
                        text = "Media servers (DLNA)",
                        action = if (scanning) null else "Scan again",
                        onAction = { scanCount++ },
                    )
                }
                if (scanning) {
                    item { BusyRow("Looking for media servers…") }
                } else if (servers.isEmpty()) {
                    item { HintText("No media server found on this Wi-Fi.") }
                }
                items(servers, key = { "dlna:" + it.controlUrl }) { server ->
                    BrowseRow(name = server.name, folder = true) {
                        stack.add(BrowsePlace.Dlna(server, "0", server.name))
                    }
                }

                item { SectionTitle(text = "Shared folder (SMB)") }
                item {
                    BrowseField(
                        value = address,
                        onChange = { address = it },
                        placeholder = "smb://192.168.1.5/Movies",
                        keyboardType = KeyboardType.Uri,
                        tag = "smb_address",
                    )
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) {
                            BrowseField(user, { user = it }, "Username (optional)", KeyboardType.Text, "smb_user")
                        }
                        Box(Modifier.weight(1f)) {
                            BrowseField(password, { password = it }, "Password", KeyboardType.Password, "smb_password", secret = true)
                        }
                    }
                }
                item {
                    Surface(
                        onClick = { openSmb(address) },
                        enabled = address.isNotBlank(),
                        shape = RoundedCornerShape(23.dp),
                        color = if (address.isNotBlank()) Color.White else MochiTokens.ElevatedSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("smb_open"),
                    ) {
                        Text(
                            text = "Open folder",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (address.isNotBlank()) Color.Black else MochiTokens.SubtleText,
                            modifier = Modifier.padding(vertical = 12.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
                error?.let { msg -> item { HintText(msg, isError = true) } }
                if (places.isNotEmpty()) {
                    item { SectionTitle(text = "Saved folders") }
                    items(places, key = { "place:$it" }) { place ->
                        BrowseRow(
                            name = place.removePrefix("smb://"),
                            folder = true,
                            onRemove = {
                                SmbCredentialsStore.forgetPlace(context, place)
                                places = SmbCredentialsStore.places(context)
                            },
                        ) {
                            error = null
                            val loc = SmbLocation.parse(place)
                            stack.add(BrowsePlace.Smb(place, loc?.share?.ifBlank { loc.host } ?: place))
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when {
                    loading -> item { BusyRow("Opening…") }
                    error != null -> item { HintText(error.orEmpty(), isError = true) }
                    entries.isEmpty() -> item { HintText("No folders or videos here.") }
                }
                items(entries, key = { (if (it.isFolder) "d:" else "f:") + it.target }) { entry ->
                    BrowseRow(name = entry.name, folder = entry.isFolder, sizeBytes = entry.sizeBytes) {
                        if (entry.isFolder) {
                            when (val place = current) {
                                is BrowsePlace.Smb -> stack.add(BrowsePlace.Smb(entry.target, entry.name))
                                is BrowsePlace.Dlna -> stack.add(BrowsePlace.Dlna(place.server, entry.target, entry.name))
                                null -> Unit
                            }
                        } else {
                            scope.launch { onPlay(entry.target) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.weight(1f),
        )
        if (action != null) {
            Text(
                text = action,
                fontSize = 11.5.sp,
                color = BROWSE_ACCENT,
                modifier = Modifier
                    .clickable(onClick = onAction)
                    .padding(4.dp),
            )
        }
    }
}

@Composable
private fun BusyRow(text: String) {
    Row(
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = BROWSE_ACCENT)
        Text(text = text, fontSize = 12.sp, color = MochiTokens.SubtleText)
    }
}

@Composable
private fun HintText(text: String, isError: Boolean = false) {
    Text(
        text = text,
        fontSize = 12.sp,
        color = if (isError) MochiTokens.DestructiveAccent else MochiTokens.SubtleText,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
    )
}

@Composable
private fun BrowseField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType,
    tag: String,
    secret: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
        placeholder = { Text(placeholder, color = MochiTokens.SubtleText, fontSize = 12.5.sp) },
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        shape = RoundedCornerShape(14.dp),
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
}

@Composable
private fun BrowseRow(
    name: String,
    folder: Boolean,
    sizeBytes: Long = -1L,
    onRemove: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MochiTokens.CardSurface,
        border = BorderStroke(0.6.dp, MochiTokens.HairlineBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (folder) NextIcons.Folder else NextIcons.Play,
                contentDescription = null,
                tint = if (folder) BROWSE_ACCENT else Color.White,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    fontSize = 13.sp,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (sizeBytes > 0) {
                    Text(text = formatSize(sizeBytes), fontSize = 11.sp, color = MochiTokens.SubtleText)
                }
            }
            if (onRemove != null) {
                IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
                    Icon(NextIcons.Close, contentDescription = "Remove", tint = MochiTokens.SubtleText, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

private fun formatSize(bytes: Long): String {
    val gb = bytes / 1_073_741_824.0
    if (gb >= 1) return String.format(java.util.Locale.US, "%.1f GB", gb)
    val mb = bytes / 1_048_576.0
    return String.format(java.util.Locale.US, "%.0f MB", mb)
}
