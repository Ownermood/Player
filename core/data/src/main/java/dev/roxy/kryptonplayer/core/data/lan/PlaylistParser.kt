package dev.roxy.kryptonplayer.core.data.lan

import java.net.URI

/** Reads .m3u / .m3u8 / .pls text: either an HLS stream (play as is) or a channel list. */
object PlaylistParser {
    data class Channel(val name: String, val url: String, val group: String? = null)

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
            if (line.startsWith("#")) continue
            val url = resolve(line, baseUrl) ?: continue
            out += Channel(pendingName ?: url.substringBefore('?').substringAfterLast('/').ifBlank { url }, url, pendingGroup)
            pendingName = null
            pendingGroup = null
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
