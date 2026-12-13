package dev.roxy.kryptonplayer.core.data.lan

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Base64
import java.net.URLDecoder

/**
 * What a licensed DRM stream needs, exactly as the user (or their playlist) supplied it.
 * The app only hands this to Android's own DRM system; it never extracts or unwraps keys.
 */
data class DrmSpec(
    /** "widevine" or "clearkey". */
    val scheme: String,
    /** License server address (Widevine, or ClearKey with a server). */
    val licenseUrl: String? = null,
    /** ClearKey key pairs, key id (hex) to key (hex). */
    val clearKeys: Map<String, String> = emptyMap(),
    /** Extra headers for the license request. */
    val licenseHeaders: Map<String, String> = emptyMap(),
) {
    val isUsable: Boolean
        get() = when (scheme) {
            SCHEME_WIDEVINE -> !licenseUrl.isNullOrBlank()
            SCHEME_CLEARKEY -> clearKeys.isNotEmpty() || !licenseUrl.isNullOrBlank()
            else -> false
        }

    companion object {
        const val SCHEME_WIDEVINE = "widevine"
        const val SCHEME_CLEARKEY = "clearkey"

        fun schemeFrom(raw: String?): String? {
            val v = raw?.trim()?.lowercase() ?: return null
            return when {
                v.contains("widevine") -> SCHEME_WIDEVINE
                v.contains("clearkey") -> SCHEME_CLEARKEY
                else -> null
            }
        }

        /**
         * Reads a license value: a URL (optionally Kodi style `url|Header=val&H2=val`),
         * `kid:key` pairs (comma or space separated, hex or base64url), or a JSON object of
         * `"kid":"key"` pairs.
         */
        fun fromLicenseValue(scheme: String, value: String?): DrmSpec {
            val v = value?.trim().orEmpty()
            if (v.isEmpty()) return DrmSpec(scheme)
            if (v.startsWith("http://", true) || v.startsWith("https://", true)) {
                val url = v.substringBefore('|')
                val headers = if (v.contains('|')) parseHeaderString(v.substringAfter('|').substringBefore('|')) else emptyMap()
                return DrmSpec(scheme, licenseUrl = url, licenseHeaders = headers)
            }
            return DrmSpec(scheme, clearKeys = parseKeyPairs(v))
        }

        fun parseKeyPairs(raw: String): Map<String, String> {
            val out = linkedMapOf<String, String>()
            val text = raw.trim()
            if (text.startsWith("{")) {
                Regex("\"([^\"]+)\"\\s*:\\s*\"([^\"]+)\"").findAll(text).forEach { m ->
                    val kid = toHex(m.groupValues[1]); val key = toHex(m.groupValues[2])
                    if (kid != null && key != null) out[kid] = key
                }
                return out
            }
            text.split(',', ' ', '\n', ';').map { it.trim() }.filter { it.contains(':') }.forEach { pair ->
                val kid = toHex(pair.substringBefore(':'))
                val key = toHex(pair.substringAfter(':'))
                if (kid != null && key != null) out[kid] = key
            }
            return out
        }

        /** Accepts a 16-byte value as hex (with or without dashes) or base64/base64url; returns lowercase hex. */
        fun toHex(raw: String): String? {
            val s = raw.trim().replace("-", "")
            if (s.length == 32 && s.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return s.lowercase()
            return runCatching {
                val bytes = Base64.decode(s.replace('-', '+').replace('_', '/'), Base64.DEFAULT)
                if (bytes.size != 16) null else bytes.joinToString("") { "%02x".format(it) }
            }.getOrNull()
        }

        /** `Name=value&Other=value` (values may be URL-encoded), or one `Name: value` per line. */
        fun parseHeaderString(raw: String?): Map<String, String> {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return emptyMap()
            val out = linkedMapOf<String, String>()
            if (text.contains('\n') || (text.contains(':') && !text.contains('='))) {
                text.lineSequence().map { it.trim() }.filter { it.contains(':') }.forEach {
                    val k = it.substringBefore(':').trim(); val v = it.substringAfter(':').trim()
                    if (k.isNotEmpty()) out[k] = v
                }
                return out
            }
            text.split('&').forEach { part ->
                if (!part.contains('=')) return@forEach
                val k = part.substringBefore('=').trim()
                val v = runCatching { URLDecoder.decode(part.substringAfter('='), "UTF-8") }.getOrDefault(part.substringAfter('='))
                if (k.isNotEmpty()) out[k] = v.trim()
            }
            return out
        }
    }
}

/** Opens the separate DRM player screen (Media3), which only handles streams with a [DrmSpec]. */
object DrmLaunch {
    const val EXTRA_URL = "villan_drm_url"
    const val EXTRA_TITLE = "villan_drm_title"
    const val EXTRA_SCHEME = "villan_drm_scheme"
    const val EXTRA_LICENSE = "villan_drm_license"
    const val EXTRA_KEYS = "villan_drm_keys"
    const val EXTRA_LICENSE_HEADERS = "villan_drm_license_headers"
    const val EXTRA_STREAM_HEADERS = "villan_drm_stream_headers"
    const val EXTRA_MANIFEST = "villan_drm_manifest"
    private const val ACTIVITY = "dev.roxy.kryptonplayer.feature.player.DrmPlayerActivity"

    fun intent(
        context: Context,
        url: String,
        spec: DrmSpec,
        title: String? = null,
        streamHeaders: Map<String, String> = emptyMap(),
        manifestType: String? = null,
    ): Intent = Intent().apply {
        component = ComponentName(context.packageName, ACTIVITY)
        putExtra(EXTRA_URL, url)
        putExtra(EXTRA_TITLE, title)
        putExtra(EXTRA_SCHEME, spec.scheme)
        putExtra(EXTRA_LICENSE, spec.licenseUrl)
        putExtra(EXTRA_KEYS, spec.clearKeys.entries.joinToString(",") { "${it.key}:${it.value}" })
        putExtra(EXTRA_LICENSE_HEADERS, spec.licenseHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" })
        putExtra(EXTRA_STREAM_HEADERS, streamHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" })
        putExtra(EXTRA_MANIFEST, manifestType)
    }
}
