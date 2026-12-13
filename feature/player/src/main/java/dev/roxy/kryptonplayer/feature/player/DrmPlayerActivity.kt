package dev.roxy.kryptonplayer.feature.player

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import dev.roxy.kryptonplayer.core.data.lan.DrmLaunch
import dev.roxy.kryptonplayer.core.data.lan.DrmSpec

/**
 * Plays licensed DRM streams (Widevine, ClearKey) with Media3, using only what the user supplied:
 * a license server address and headers, or ClearKey key pairs. Everything else plays in mpv.
 */
@OptIn(UnstableApi::class)
class DrmPlayerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var messageView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = PlayerView(this).apply {
            setShowNextButton(false)
            setShowPreviousButton(false)
            keepScreenOn = true
        }
        messageView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            visibility = View.GONE
        }
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        root.addView(messageView, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        setContentView(root)
        hideSystemBars()
        startPlayback()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun showMessage(text: String) {
        messageView.text = text
        messageView.visibility = View.VISIBLE
    }

    private fun startPlayback() {
        val url = intent.getStringExtra(DrmLaunch.EXTRA_URL)?.trim().orEmpty()
        val scheme = intent.getStringExtra(DrmLaunch.EXTRA_SCHEME).orEmpty()
        if (url.isEmpty()) {
            showMessage("No stream address")
            return
        }
        if (url.startsWith("http://", ignoreCase = true)) {
            showMessage("DRM streams need an https:// address")
            Log.w(TAG, "refused cleartext DRM stream")
            return
        }
        val spec = DrmSpec(
            scheme = scheme,
            licenseUrl = intent.getStringExtra(DrmLaunch.EXTRA_LICENSE)?.trim()?.ifEmpty { null },
            clearKeys = DrmSpec.parseKeyPairs(intent.getStringExtra(DrmLaunch.EXTRA_KEYS).orEmpty()),
            licenseHeaders = DrmSpec.parseHeaderString(intent.getStringExtra(DrmLaunch.EXTRA_LICENSE_HEADERS)),
        )
        if (!spec.isUsable) {
            showMessage(
                if (scheme == DrmSpec.SCHEME_WIDEVINE) "Widevine needs a license server address"
                else "ClearKey needs key pairs (kid:key) or a license server address",
            )
            return
        }
        val streamHeaders = DrmSpec.parseHeaderString(intent.getStringExtra(DrmLaunch.EXTRA_STREAM_HEADERS))
        val userAgent = streamHeaders.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: "VillanPlayer/Android"
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(streamHeaders.filterKeys { !it.equals("User-Agent", true) })

        val uuid = if (spec.scheme == DrmSpec.SCHEME_WIDEVINE) C.WIDEVINE_UUID else C.CLEARKEY_UUID
        val sourceFactory = DefaultMediaSourceFactory(this).setDataSourceFactory(httpFactory)
        val drmConfig = MediaItem.DrmConfiguration.Builder(uuid).setMultiSession(true)
        if (spec.scheme == DrmSpec.SCHEME_CLEARKEY && spec.clearKeys.isNotEmpty()) {
            // The user's own key pairs go straight to Android's ClearKey DRM as a local license.
            val callback = LocalMediaDrmCallback(clearKeyLicense(spec.clearKeys).toByteArray())
            val manager = DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .setMultiSession(true)
                .build(callback)
            sourceFactory.setDrmSessionManagerProvider { manager }
        } else {
            spec.licenseUrl?.let { drmConfig.setLicenseUri(it) }
            if (spec.licenseHeaders.isNotEmpty()) drmConfig.setLicenseRequestHeaders(spec.licenseHeaders)
        }

        val manifest = intent.getStringExtra(DrmLaunch.EXTRA_MANIFEST)
        val path = url.substringBefore('?').lowercase()
        val mime = when {
            manifest == "mpd" || path.endsWith(".mpd") || path.contains("/manifest(format=mpd") -> MimeTypes.APPLICATION_MPD
            manifest == "hls" || path.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
            else -> null
        }
        val title = intent.getStringExtra(DrmLaunch.EXTRA_TITLE)
        val item = MediaItem.Builder()
            .setUri(url)
            .setDrmConfiguration(drmConfig.build())
            .apply { mime?.let { setMimeType(it) } }
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
            .build()

        val exo = ExoPlayer.Builder(this).setMediaSourceFactory(sourceFactory).build()
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                Log.i(TAG, "state=$state")
                if (state == Player.STATE_READY) messageView.visibility = View.GONE
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                Log.i(TAG, "isPlaying=$isPlaying")
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "error ${error.errorCodeName}", error)
                showMessage(friendlyError(error))
            }
        })
        playerView.player = exo
        exo.setMediaItem(item)
        exo.playWhenReady = true
        exo.prepare()
        player = exo
        Log.i(TAG, "started scheme=${spec.scheme} keys=${spec.clearKeys.size} licenseUrl=${spec.licenseUrl != null}")
    }

    private fun friendlyError(error: PlaybackException): String = when (error.errorCode) {
        PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED ->
            "The license server refused or could not be reached. Check the license address and headers."
        PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED ->
            "This phone's DRM can't play this stream."
        PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION,
        PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
        PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
        PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED,
        PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED,
        PlaybackException.ERROR_CODE_DRM_UNSPECIFIED ->
            "The stream could not be unlocked with the license or keys given."
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "The stream could not be reached."
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> "DRM streams need an https:// address"
        else -> "Playback failed (${error.errorCodeName})"
    }

    override fun onStart() {
        super.onStart()
        player?.play()
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        playerView.player = null
        player?.release()
        player = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "VillanDrm"

        /** ClearKey license (W3C JSON Web Key set) built from the user's own hex key pairs. */
        fun clearKeyLicense(keys: Map<String, String>): String {
            fun b64url(hex: String): String {
                val bytes = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                return android.util.Base64.encodeToString(bytes, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
            }
            return keys.entries.joinToString(",", prefix = "{\"keys\":[", postfix = "],\"type\":\"temporary\"}") { (kid, key) ->
                "{\"kty\":\"oct\",\"kid\":\"${b64url(kid)}\",\"k\":\"${b64url(key)}\"}"
            }
        }
    }
}
