package dev.roxy.kryptonplayer.feature.player

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import androidx.core.net.toUri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.util.Consumer
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import dev.roxy.kryptonplayer.core.common.extensions.getMediaContentUri
import dev.roxy.kryptonplayer.core.common.extensions.safeQueryParameter
import dev.roxy.kryptonplayer.core.common.playback.PlaybackController
import dev.roxy.kryptonplayer.core.common.playback.PlaybackEvent
import dev.roxy.kryptonplayer.core.common.playback.PlaybackLoopMode
import dev.roxy.kryptonplayer.core.ui.theme.KryptonPlayerTheme
import dev.roxy.kryptonplayer.core.ui.theme.LocalPlaybackController
import dev.roxy.kryptonplayer.feature.player.extensions.registerForSuspendActivityResult
import dev.roxy.kryptonplayer.feature.player.extensions.seekBack
import dev.roxy.kryptonplayer.feature.player.extensions.seekForward
import dev.roxy.kryptonplayer.feature.player.utils.PlayerApi
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val LocalUseMaterialYouControls = compositionLocalOf { false }

@SuppressLint("UnsafeOptInUsageError")
@AndroidEntryPoint
class PlayerActivity : ComponentActivity() {

    private val viewModel: PlayerViewModel by viewModels()
    val playerPreferences get() = viewModel.uiState.value.playerPreferences

    private val onWindowAttributesChangedListener = CopyOnWriteArrayList<Consumer<WindowManager.LayoutParams?>>()

    private var isPlaybackFinished = false
    private var playInBackground: Boolean = false
    private var isIntentNew: Boolean = true
    private var isStarted: Boolean = false
    private var handledNewIntentInBackground: Boolean = false
    private var playVideoJob: Job? = null

    /**
     * Player
     */
    @Inject
    lateinit var playbackController: PlaybackController

    private var eventsJob: Job? = null
    private lateinit var playerApi: PlayerApi

    private val subtitleFileSuspendLauncher = registerForSuspendActivityResult(OpenDocument())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        playerApi = PlayerApi(this)
        intent?.data?.let { initialUri ->
            if (initialUri.path?.contains("/sync/join/") != true && initialUri.host != "sync") {
                playbackController.prewarmUri(initialUri)
            }
        }
        // Eagerly materialize the Hilt ViewModel on the main thread before any background coroutines run.
        val playerViewModel = viewModel

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        setContent {
            val uiState by playerViewModel.uiState.collectAsStateWithLifecycle()
            val appPreferences = uiState.applicationPreferences ?: dev.roxy.kryptonplayer.core.model.ApplicationPreferences()
            CompositionLocalProvider(
                LocalUseMaterialYouControls provides (uiState.playerPreferences?.useMaterialYouControls == true),
                LocalPlaybackController provides playbackController,
            ) {
                KryptonPlayerTheme(
                    darkTheme = true,
                    highContrastDarkTheme = appPreferences.useHighContrastDarkTheme,
                    dynamicColor = appPreferences.useDynamicColors,
                    customThemeValue = appPreferences.customThemeValue,
                    pureBlack = appPreferences.pureBlack,
                ) {
                    MediaPlayerScreen(
                        player = playbackController,
                        viewModel = playerViewModel,
                        playerPreferences = uiState.playerPreferences ?: return@KryptonPlayerTheme,
                        appPreferences = appPreferences,
                        onSelectSubtitleClick = {
                            lifecycleScope.launch {
                                val uri = subtitleFileSuspendLauncher.launch(
                                    arrayOf(
                                        "application/x-subrip",
                                        "application/ttml+xml",
                                        "text/vtt",
                                        "text/x-ssa",
                                        "application/octet-stream",
                                        "text/*",
                                    ),
                                ) ?: return@launch
                                runCatching {
                                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                playbackController.addExternalSubtitle(uri, select = true)
                            }
                        },
                        onOnlineSubtitleSelected = { file ->
                            playbackController.addExternalSubtitle(Uri.fromFile(file), select = true)
                        },
                        onBackClick = { finishAndStopPlayerSession() },
                        onPlayInBackgroundClick = {
                            playInBackground = true
                            finish()
                        },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        isStarted = true
        eventsJob?.cancel()
        eventsJob = lifecycleScope.launch {
            playbackController.events.collect { event ->
                when (event) {
                    is PlaybackEvent.MediaItemTransition -> {
                        intent.data = event.item?.uri
                    }
                    is PlaybackEvent.IsPlayingChanged -> {
                        updateKeepScreenOnFlag()
                    }
                    is PlaybackEvent.PlaybackEnded -> {
                        if (playbackController.state.value.repeatMode == PlaybackLoopMode.OFF) {
                            isPlaybackFinished = true
                            finishAndStopPlayerSession()
                        }
                    }
                    else -> Unit
                }
            }
        }
        updateKeepScreenOnFlag()
        if (handledNewIntentInBackground) {
            handledNewIntentInBackground = false
        } else {
            startPlayback()
        }
    }

    override fun onStop() {
        isStarted = false
        val snap = playbackController.state.value
        viewModel.playWhenReady = snap.isPlaying || snap.isLoading
        eventsJob?.cancel()
        eventsJob = null

        val shouldPlayInBackground = playInBackground || playerPreferences?.autoBackgroundPlay == true
        if (subtitleFileSuspendLauncher.isAwaitingResult || !shouldPlayInBackground) {
            playbackController.pause()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode) {
            finish()
            if (!shouldPlayInBackground) {
                playbackController.stop(clearPlaylist = true)
            }
        }
        super.onStop()
    }

    override fun onDestroy() {
        val shouldPlayInBackground = playInBackground || playerPreferences?.autoBackgroundPlay == true
        if (isFinishing && !isChangingConfigurations && !shouldPlayInBackground) {
            runCatching { playbackController.stop(clearPlaylist = true) }
        }
        super.onDestroy()
    }

    private fun startPlayback() {
        val uri = intent.data ?: return

        val isCustomScheme = (uri.scheme == "kryptonplayer" || uri.scheme == "nextplayer") && uri.host == "sync" && uri.pathSegments.firstOrNull() == "join"
        val isHttpsScheme = (uri.scheme == "http" || uri.scheme == "https") && dev.roxy.kryptonplayer.core.data.network.NetworkConfig.isWorkerHost(uri.host) && uri.path?.contains("/sync/join/") == true

        if (isCustomScheme || isHttpsScheme) {
            val roomId = uri.lastPathSegment
            if (roomId != null) {
                joinWatchPartyFromDeepLink(roomId)
                return
            }
        }

        val qualityUrls = intent.getStringArrayListExtra("quality_urls")
        if (qualityUrls != null) {
            viewModel.setQualityUrls(qualityUrls)
        }

        val snap = playbackController.state.value
        val currentItem = snap.currentItem
        val isSessionActive = !snap.isEnded && !snap.isIdle && snap.error == null && snap.playlist.isNotEmpty()
        val returningFromBackground = !isIntentNew && currentItem != null && isSessionActive
        val isNewUriTheCurrentMediaItem = currentItem?.uri?.toString() == uri.toString() && isSessionActive

        if (returningFromBackground || isNewUriTheCurrentMediaItem) {
            isIntentNew = false
            if (viewModel.playWhenReady) {
                playbackController.play()
            } else {
                playbackController.pause()
            }
            return
        }

        isIntentNew = false

        playVideoJob?.cancel()
        playVideoJob = lifecycleScope.launch {
            if (dev.roxy.kryptonplayer.core.data.lan.PlaylistParser.looksLikePlaylistName(uri.toString()) ||
                dev.roxy.kryptonplayer.core.data.lan.PlaylistParser.isPlaylistMime(intent.type)
            ) {
                when (val pick = pickFromPlaylist(uri)) {
                    PlaylistPick.Cancelled -> { finish(); return@launch }
                    is PlaylistPick.PlayDrm -> {
                        val ch = pick.channel
                        android.util.Log.i("VillanPlaylist", "opening DRM channel in the DRM player")
                        startActivity(
                            dev.roxy.kryptonplayer.core.data.lan.DrmLaunch.intent(
                                this@PlayerActivity, ch.url, ch.drm!!, ch.name, ch.streamHeaders, ch.manifestType,
                            ),
                        )
                        finish()
                        return@launch
                    }
                    is PlaylistPick.Play -> {
                        android.util.Log.i("VillanPlaylist", "playing picked entry")
                        intent.setDataAndType(pick.uri, null)
                        playVideo(pick.uri)
                        return@launch
                    }
                }
            }
            playVideo(uri)
        }
    }

    private sealed class PlaylistPick {
        object Cancelled : PlaylistPick()
        data class Play(val uri: Uri) : PlaylistPick()
        /** A channel whose list gives license info: it opens in the separate DRM player. */
        data class PlayDrm(val channel: dev.roxy.kryptonplayer.core.data.lan.PlaylistParser.Channel) : PlaylistPick()
    }

    private fun pickFor(channel: dev.roxy.kryptonplayer.core.data.lan.PlaylistParser.Channel): PlaylistPick =
        if (channel.drm != null) PlaylistPick.PlayDrm(channel) else PlaylistPick.Play(Uri.parse(channel.url))

    /**
     * A channel-list playlist (.m3u / .m3u8 / .pls) shows a list to pick from.
     * HLS manifests and anything unreadable go to the player unchanged.
     */
    private suspend fun pickFromPlaylist(uri: Uri): PlaylistPick {
        val text = withContext(Dispatchers.IO) { readPlaylistText(uri) } ?: return PlaylistPick.Play(uri)
        val base = uri.toString().takeIf { it.startsWith("http", ignoreCase = true) }
        val parsed = withContext(Dispatchers.Default) {
            runCatching { dev.roxy.kryptonplayer.core.data.lan.PlaylistParser.parse(text, base) }.getOrNull()
        }
        val channels = (parsed as? dev.roxy.kryptonplayer.core.data.lan.PlaylistParser.Result.Channels)?.items
            ?: return PlaylistPick.Play(uri)
        if (channels.size == 1) return pickFor(channels.first())
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val labels = channels.map { ch -> ch.group?.let { "${ch.name}  ·  $it" } ?: ch.name }.toTypedArray()
            val dialog = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Channels (${channels.size})")
                .setItems(labels) { _, which ->
                    if (cont.isActive) cont.resumeWith(Result.success(pickFor(channels[which])))
                }
                .setOnCancelListener {
                    if (cont.isActive) cont.resumeWith(Result.success(PlaylistPick.Cancelled))
                }
                .create()
            dialog.show()
            cont.invokeOnCancellation { runCatching { dialog.dismiss() } }
        }
    }

    private fun readPlaylistText(uri: Uri): String? = runCatching {
        val limit = 4 * 1024 * 1024
        when (uri.scheme?.lowercase()) {
            "content", "file" -> contentResolver.openInputStream(uri)?.use { input ->
                val bytes = input.readNBytesCompat(limit)
                String(bytes, Charsets.UTF_8)
            }
            "http" -> dev.roxy.kryptonplayer.core.data.lan.LanHttp.request(uri.toString()).take(limit)
            "https" -> {
                val conn = (java.net.URL(uri.toString()).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 8000
                    instanceFollowRedirects = true
                }
                try {
                    if (conn.responseCode !in 200..299) return@runCatching null
                    conn.inputStream.use { String(it.readNBytesCompat(limit), Charsets.UTF_8) }
                } finally {
                    conn.disconnect()
                }
            }
            else -> null
        }
    }.getOrNull()

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun joinWatchPartyFromDeepLink(roomId: String) {
        viewModel.joinWatchPartyFromDeepLink(roomId) { streamUrl, videoName, err ->
            if (err != null) {
                android.widget.Toast.makeText(this, err, android.widget.Toast.LENGTH_LONG).show()
                finish()
            } else if (streamUrl != null) {
                intent.data = Uri.parse(streamUrl)
                intent.putExtra("watch_party_room_id", roomId)
                isIntentNew = true
                startPlayback()
            }
        }
    }

    private suspend fun playVideo(uri: Uri) = withContext(Dispatchers.Main.immediate) {
        val currentIntent = intent
        val isTelegramMedia = currentIntent.getBooleanExtra("is_telegram_cloud", false) ||
            uri.scheme == "tdlib" ||
            uri.path?.contains("offline_media") == true ||
            (uri.scheme == "file" && (uri.path?.contains("/files/") == true || uri.path?.contains("offline_media") == true))

        val apiPlaylist = playerApi.getPlaylist()
        val apiTitle = playerApi.title
        val apiPosition = playerApi.position?.toLong()
        val apiSubs = playerApi.getSubs().map { it.uri }

        val mediaContentUri = if (isTelegramMedia) {
            null
        } else {
            withContext(Dispatchers.IO) { getMediaContentUri(uri) }
        }

        val playlist = apiPlaylist.takeIf { it.isNotEmpty() }
            ?: mediaContentUri?.let { mediaUri ->
                // ViewModelLazy must be read on Main; getPlaylistFromUri already switches to Default internally.
                val sortedVideos = viewModel.getPlaylistFromUri(mediaUri)
                withContext(Dispatchers.Default) {
                    sortedVideos
                        .map { it.uriString }
                        .toMutableList()
                        .apply {
                            if (!contains(mediaUri.toString())) {
                                add(index = 0, element = mediaUri.toString())
                            }
                        }
                }
            } ?: listOf(uri.toString())

        val targetUriStr = (mediaContentUri ?: uri).toString()
        val (mediaItemIndexToPlay, mediaItems) = withContext(Dispatchers.Default) {
            val indexToPlay = playlist.indexOfFirst { it == targetUriStr }.takeIf { it >= 0 } ?: 0
            val items = playlist.mapIndexed { index, itemUriStr ->
                val parsedUri = itemUriStr.toUri()
                val streamTitle = if (index == indexToPlay) {
                    apiTitle
                        ?: parsedUri.safeQueryParameter("title")
                        ?: parsedUri.safeQueryParameter("caption")
                        ?: parsedUri.lastPathSegment
                        ?: ""
                } else {
                    parsedUri.lastPathSegment ?: ""
                }
                val itemSubs = if (index == indexToPlay) apiSubs else emptyList()
                dev.roxy.kryptonplayer.core.common.playback.PlaybackMediaItem(
                    mediaId = itemUriStr,
                    uri = parsedUri,
                    title = streamTitle,
                    positionMs = if (index == indexToPlay) apiPosition ?: 0L else 0L,
                    externalSubtitles = itemSubs,
                )
            }
            indexToPlay to items
        }

        playbackController.setPlaylist(
            items = mediaItems,
            startIndex = mediaItemIndexToPlay,
            startPositionMs = apiPosition ?: -1L,
            playWhenReady = viewModel.playWhenReady,
        )
    }

    override fun finish() {
        if (::playerApi.isInitialized && playerApi.shouldReturnResult) {
            val snap = playbackController.state.value
            val result = playerApi.getResult(
                isPlaybackFinished = isPlaybackFinished,
                duration = snap.durationMs.takeIf { it > 0L } ?: -1L,
                position = snap.currentPositionMs,
            )
            setResult(RESULT_OK, result)
        }
        super.finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val newUri = intent.data
        if (newUri != null) {
            if (newUri.path?.contains("/sync/join/") != true && newUri.host != "sync") {
                playbackController.prewarmUri(newUri)
            }
            setIntent(intent)
            playerApi = PlayerApi(this)
            isIntentNew = true
            handledNewIntentInBackground = !isStarted
            startPlayback()
        }
    }

    private fun updateKeepScreenOnFlag() {
        if (playbackController.state.value.isPlaying) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun finishAndStopPlayerSession() {
        finish()
        playbackController.stop(clearPlaylist = true)
    }

    override fun onWindowAttributesChanged(params: WindowManager.LayoutParams?) {
        super.onWindowAttributesChanged(params)
        for (listener in onWindowAttributesChangedListener) {
            listener.accept(params)
        }
    }

    fun addOnWindowAttributesChangedListener(listener: Consumer<WindowManager.LayoutParams?>) {
        onWindowAttributesChangedListener.add(listener)
    }

    fun removeOnWindowAttributesChangedListener(listener: Consumer<WindowManager.LayoutParams?>) {
        onWindowAttributesChangedListener.remove(listener)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            dev.roxy.kryptonplayer.feature.player.state.SeekbarThumbnailState.clearAllCaches()
            System.gc()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                playbackController.togglePlayPause()
                true
            }

            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                playbackController.seekBack()
                true
            }

            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                playbackController.seekForward()
                true
            }

            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                playbackController.togglePlayPause()
                true
            }

            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                playbackController.play()
                true
            }

            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                playbackController.pause()
                true
            }

            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                playbackController.seekToNext()
                true
            }

            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                playbackController.seekToPrevious()
                true
            }

            else -> super.onKeyDown(keyCode, event)
        }
    }
}
