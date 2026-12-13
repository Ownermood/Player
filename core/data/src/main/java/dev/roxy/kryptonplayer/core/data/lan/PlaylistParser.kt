package dev.roxy.kryptonplayer.core.data.lan

import java.net.URI

/** Reads .m3u / .m3u8 / .pls text: either an HLS stream (play as is) or a channel list. */
object PlaylistParser {
    data class Channel(
        val name: String,
        val url: String,
        val group: String? = null,
        /** Set when the list gives license info (#KODIPROP); such a channel opens in the DRM player. */
        val drm: DrmSpec? = null,
        /** User-Agent / Referer etc. from #EXTVLCOPT, #KODIPROP stream_headers or a `url|Header=val` suffix. */
        val streamHeaders: Map<String, String> = emptyMap(),
        /** "mpd" or "hls" when the list says so. */
        val manifestType: String? = null,
    )

    sealed class Result {
        /** An HLS manifest: hand the original address to the player. */
        object Hls : Result()
        data class Channels(val items: List<Channel>) : Result()
        object Empty : Result()
    }

    fun looksLikePlaylistName(pathOrUrl: String?): Boolean {
        val p = pathOrUrl?.substringBefore('?')?.substringBefore('#')?.lowercase() ?: return false
        return p.endsWith(".m3u") || p.endsWith(".m3u8") || p.endsWith(".pls")
    }

    fun isPlaylistMime(mime: String?): Boolean {
        val m = mime?.lowercase() ?: return false
        return m == "audio/x-mpegurl" || m == "audio/mpegurl" || m == "application/x-mpegurl" ||
            m == "application/vnd.apple.mpegurl" || m == "audio/x-scpls" || m == "application/mpegurl"
    }

    fun parse(text: String, baseUrl: String? = null): Result {
        val body = text.removePrefix("﻿")
        if (body.lineSequence().any { it.trim().startsWith("#EXT-X-") }) return Result.Hls
        val trimmed = body.trimStart()
        val items = if (trimmed.startsWith("[playlist]", ignoreCase = true) || Regex("(?im)^File\\d+=").containsMatchIn(body)) {
            parsePls(body, baseUrl)
        } else {
            parseM3u(body, baseUrl)
        }
        return if (items.isEmpty()) Result.Empty else Result.Channels(items)
    }

    private fun parseM3u(text: String, baseUrl: String?): List<Channel> {
        val out = mutableListOf<Channel>()
        var pendingName: String? = null
        var pendingGroup: String? = null
        var licenseType: String? = null
        var licenseKey: String? = null
        var manifestType: String? = null
        val headers = linkedMapOf<String, String>()
        fun reset() {
            pendingName = null; pendingGroup = null; licenseType = null; licenseKey = null; manifestType = null; headers.clear()
        }
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingName = line.substringAfter(',', "").trim().ifEmpty { null }
                pendingGroup = Regex("group-title=\"([^\"]*)\"").find(line)?.groupValues?.get(1)?.ifBlank { null }
                continue
            }
            if (line.startsWith("#EXTGRP:", ignoreCase = true)) {
                pendingGroup = line.substringAfter(':').trim().ifEmpty { null }
                continue
            }
            if (line.startsWith("#KODIPROP:", ignoreCase = true)) {
                val prop = line.substringAfter(':')
                val key = prop.substringBefore('=').trim().lowercase()
                val value = prop.substringAfter('=', "").trim()
                when (key.substringAfterLast('.')) {
                    "license_type", "drm" -> licenseType = value
                    "license_key" -> licenseKey = value
                    "manifest_type" -> manifestType = value.lowercase()
                    "stream_headers" -> headers.putAll(DrmSpec.parseHeaderString(value))
                }
                if (key == "inputstream.adaptive.drm_legacy" && value.contains('|')) {
                    licenseType = value.substringBefore('|'); licenseKey = value.substringAfter('|')
                }
                continue
            }
            if (line.startsWith("#EXTVLCOPT:", ignoreCase = true)) {
                val opt = line.substringAfter(':')
                val k = opt.substringBefore('=').trim().lowercase()
                val v = opt.substringAfter('=', "").trim()
                when (k) {
                    "http-user-agent" -> headers["User-Agent"] = v
                    "http-referrer", "http-referer" -> headers["Referer"] = v
                    "http-origin" -> headers["Origin"] = v
                }
                continue
            }
            if (line.startsWith("#")) continue
            var entry = line
            if (entry.contains('|') && Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(entry)) {
                headers.putAll(DrmSpec.parseHeaderString(entry.substringAfter('|')))
                entry = entry.substringBefore('|')
            }
            val url = resolve(entry, baseUrl) ?: run { reset(); null } ?: continue
            val scheme = DrmSpec.schemeFrom(licenseType)
                ?: if (licenseType == null && licenseKey != null && !licenseKey!!.startsWith("http", true)) DrmSpec.SCHEME_CLEARKEY else null
            val drm = scheme?.let { DrmSpec.fromLicenseValue(it, licenseKey) }?.takeIf { it.isUsable }
            out += Channel(
                pendingName ?: url.substringBefore('?').substringAfterLast('/').ifBlank { url },
                url,
                pendingGroup,
                drm = drm,
                streamHeaders = LinkedHashMap(headers),
                manifestType = manifestType?.let { if (it.contains("mpd") || it.contains("dash")) "mpd" else if (it.contains("hls")) "hls" else null },
            )
            reset()
        }
        return out
    }

    private fun parsePls(text: String, baseUrl: String?): List<Channel> {
        val files = sortedMapOf<Int, String>()
        val titles = mutableMapOf<Int, String>()
        Regex("(?im)^(File|Title)(\\d+)=(.*)$").findAll(text).forEach { m ->
            val n = m.groupValues[2].toIntOrNull() ?: return@forEach
            val v = m.groupValues[3].trim()
            if (m.groupValues[1].equals("File", true)) files[n] = v else titles[n] = v
        }
        return files.mapNotNull { (n, f) ->
            val url = resolve(f, baseUrl) ?: return@mapNotNull null
            Channel(titles[n]?.ifBlank { null } ?: url.substringAfterLast('/'), url)
        }
    }

    private fun resolve(entry: String, baseUrl: String?): String? {
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(entry)) return entry
        if (baseUrl == null) return null
        return runCatching {
            val base = URI(baseUrl)
            if (base.scheme.equals("http", true) || base.scheme.equals("https", true)) base.resolve(entry.replace(" ", "%20")).toString() else null
        }.getOrNull()
    }
}
