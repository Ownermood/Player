package dev.roxy.kryptonplayer.core.data.lan

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * SMB sign-in details, kept in app-private storage and keyed by host, so that
 * play links and history only ever hold smb://host/share/path (no password).
 */
object SmbCredentialsStore {
    private const val PREFS = "villan_smb_places"
    private const val KEY_CREDS = "creds"
    private const val KEY_PLACES = "places"

    data class Creds(val user: String, val password: String, val domain: String)

    fun save(context: Context, host: String, user: String, password: String, domain: String = "") {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val all = runCatching { JSONObject(prefs.getString(KEY_CREDS, "{}") ?: "{}") }.getOrDefault(JSONObject())
        if (user.isBlank() && password.isBlank()) {
            all.remove(host.lowercase())
        } else {
            all.put(host.lowercase(), JSONObject().put("u", user).put("p", password).put("d", domain))
        }
        prefs.edit().putString(KEY_CREDS, all.toString()).apply()
    }

    fun get(context: Context, host: String): Creds? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val all = runCatching { JSONObject(prefs.getString(KEY_CREDS, "{}") ?: "{}") }.getOrNull() ?: return null
        val o = all.optJSONObject(host.lowercase()) ?: return null
        return Creds(o.optString("u"), o.optString("p"), o.optString("d"))
    }

    fun places(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PLACES, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
    }

    fun rememberPlace(context: Context, address: String) {
        val updated = (listOf(address) + places(context).filterNot { it.equals(address, ignoreCase = true) }).take(8)
        val arr = JSONArray().apply { updated.forEach { put(it) } }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PLACES, arr.toString()).apply()
    }

    fun forgetPlace(context: Context, address: String) {
        val updated = places(context).filterNot { it.equals(address, ignoreCase = true) }
        val arr = JSONArray().apply { updated.forEach { put(it) } }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PLACES, arr.toString()).apply()
    }
}
