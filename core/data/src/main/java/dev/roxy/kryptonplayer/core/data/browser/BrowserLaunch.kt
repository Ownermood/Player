package dev.roxy.kryptonplayer.core.data.browser

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** Opens the in-app browser (a WebView screen in the player module). */
object BrowserLaunch {
    const val EXTRA_URL = "villan_browser_url"
    private const val ACTIVITY = "dev.roxy.kryptonplayer.feature.player.browser.BrowserActivity"

    fun intent(context: Context, url: String? = null): Intent = Intent().apply {
        component = ComponentName(context.packageName, ACTIVITY)
        if (!url.isNullOrBlank()) putExtra(EXTRA_URL, url.trim())
        if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun open(context: Context, url: String? = null) {
        context.startActivity(intent(context, url))
    }
}
