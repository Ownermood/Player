package dev.roxy.kryptonplayer.feature.player.browser

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.roxy.kryptonplayer.core.data.browser.BrowserLaunch
import dev.roxy.kryptonplayer.feature.player.PlayerActivity
import org.json.JSONArray
import org.json.JSONObject

/**
 * Simple in-app browser on Android's own WebView: address bar, tabs, back/forward, home with
 * bookmarks, history, full-screen video, normal-file downloads and "Play in Villan" for plain
 * video links. DRM video plays only inside the site's own player; nothing is downloaded or extracted.
 */
class BrowserActivity : ComponentActivity() {

    private class Tab(val webView: WebView, val incognito: Boolean) {
        var title: String = ""
        val isHome: Boolean get() = webView.url.isNullOrBlank() || webView.url == "about:blank"
    }

    private val tabs = mutableListOf<Tab>()
    private var current = -1

    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout
    private lateinit var homeView: ScrollView
    private lateinit var address: EditText
    private lateinit var progress: ProgressBar
    private lateinit var backBtn: TextView
    private lateinit var forwardBtn: TextView
    private lateinit var reloadBtn: TextView
    private lateinit var starBtn: TextView
    private lateinit var tabsBtn: TextView
    private lateinit var store: BrowserStore

    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var orientationBeforeFullscreen = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    private val bg = Color.parseColor("#0E0F13")
    private val bar = Color.parseColor("#1A1C23")
    private val accent = Color.parseColor("#E53935")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = BrowserStore(this)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.statusBarColor = bar
        buildUi()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleBack()
        })
        newTab(intent.getStringExtra(BrowserLaunch.EXTRA_URL), incognito = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(BrowserLaunch.EXTRA_URL)?.let { newTab(it, incognito = false) }
    }

    // ---------- UI ----------

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun barButton(label: String, desc: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        contentDescription = desc
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        gravity = Gravity.CENTER
        minWidth = dp(40)
        setPadding(dp(6), dp(4), dp(6), dp(4))
        setOnClickListener { onClick() }
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(bg) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bar)
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        backBtn = barButton("‹", "Back") { currentTab()?.webView?.takeIf { it.canGoBack() }?.goBack() }
        forwardBtn = barButton("›", "Forward") { currentTab()?.webView?.takeIf { it.canGoForward() }?.goForward() }
        address = EditText(this).apply {
            hint = "Search Google or type a site"
            setHintTextColor(Color.parseColor("#8A8F9C"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI or android.text.InputType.TYPE_CLASS_TEXT
            background = GradientDrawable().apply { setColor(Color.parseColor("#262933")); cornerRadius = dp(18).toFloat() }
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setSelectAllOnFocus(true)
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    go(text.toString()); true
                } else false
            }
        }
        reloadBtn = barButton("↻", "Reload") {
            val wv = currentTab()?.webView ?: return@barButton
            if (progress.visibility == View.VISIBLE) wv.stopLoading() else wv.reload()
        }
        starBtn = barButton("☆", "Bookmark") { toggleBookmark() }
        tabsBtn = barButton("1", "Tabs") { showTabs() }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply { setStroke(dp(2), Color.WHITE); cornerRadius = dp(5).toFloat() }
            minWidth = dp(28); minHeight = dp(28)
        }
        val menuBtn = barButton("⋮", "Menu") { showMenu() }
        top.addView(backBtn)
        top.addView(forwardBtn)
        top.addView(address, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        top.addView(reloadBtn)
        top.addView(starBtn)
        top.addView(tabsBtn, LinearLayout.LayoutParams(dp(30), dp(30)).apply { setMargins(dp(6), 0, dp(6), 0) })
        top.addView(menuBtn)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        content = FrameLayout(this)
        homeView = ScrollView(this)
        content.addView(homeView, FrameLayout.LayoutParams(-1, -1))

        column.addView(top, LinearLayout.LayoutParams(-1, -2))
        column.addView(progress, LinearLayout.LayoutParams(-1, dp(3)))
        column.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
    }

    private fun renderHome() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(28), dp(18), dp(28))
        }
        box.addView(TextView(this).apply {
            text = if (currentTab()?.incognito == true) "Private tab" else "Villan Browser"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.DEFAULT_BOLD
        })
        box.addView(TextView(this).apply {
            text = if (currentTab()?.incognito == true) "History is not saved in this tab." else "Search or type a site above. Saved sites show here."
            setTextColor(Color.parseColor("#8A8F9C"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(18))
        })
        val marks = store.bookmarks()
        if (marks.isEmpty()) {
            box.addView(TextView(this).apply {
                text = "No bookmarks yet. Open a site and tap ☆ to save it."
                setTextColor(Color.parseColor("#B0B4BE"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            })
        } else {
            val grid = GridLayout(this).apply { columnCount = 3 }
            marks.forEach { (url, title) ->
                val tile = TextView(this).apply {
                    text = title.ifBlank { Uri.parse(url).host ?: url }
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 2
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply { setColor(bar); cornerRadius = dp(12).toFloat() }
                    setPadding(dp(8), dp(14), dp(8), dp(14))
                    setOnClickListener { go(url) }
                    setOnLongClickListener {
                        AlertDialog.Builder(this@BrowserActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle(text)
                            .setItems(arrayOf("Open in new tab", "Remove bookmark")) { _, which ->
                                if (which == 0) newTab(url, incognito = false) else { store.removeBookmark(url); renderHome() }
                            }.show()
                        true
                    }
                }
                grid.addView(tile, GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(dp(5), dp(5), dp(5), dp(5))
                })
            }
            box.addView(grid)
        }
        homeView.removeAllViews()
        homeView.addView(box)
    }

    // ---------- Tabs ----------

    private fun currentTab(): Tab? = tabs.getOrNull(current)

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(incognito: Boolean): WebView = WebView(this).apply {
        setBackgroundColor(Color.WHITE)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            if (incognito) cacheMode = WebSettings.LOAD_NO_CACHE
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        webViewClient = PageClient()
        webChromeClient = ChromeClient()
        setDownloadListener { url, userAgent, disposition, mime, _ -> onDownload(url, userAgent, disposition, mime) }
        setOnLongClickListener { onLongPress(this) }
    }

    private fun newTab(url: String?, incognito: Boolean) {
        val tab = Tab(createWebView(incognito), incognito)
        tabs += tab
        switchTo(tabs.lastIndex)
        if (!url.isNullOrBlank()) go(url) else showHomeIfNeeded()
    }

    private fun switchTo(index: Int) {
        current = index
        content.removeAllViews()
        val tab = currentTab() ?: return
        content.addView(tab.webView, FrameLayout.LayoutParams(-1, -1))
        content.addView(homeView, FrameLayout.LayoutParams(-1, -1))
        showHomeIfNeeded()
        refreshBar()
    }

    private fun closeTab(index: Int) {
        val tab = tabs.getOrNull(index) ?: return
        tabs.removeAt(index)
        content.removeView(tab.webView)
        tab.webView.destroy()
        if (tabs.isEmpty()) {
            newTab(null, incognito = false)
        } else {
            switchTo(index.coerceAtMost(tabs.lastIndex))
        }
    }

    private fun showTabs() {
        val labels = tabs.mapIndexed { i, t ->
            val name = if (t.isHome) "New tab" else t.title.ifBlank { t.webView.url.orEmpty() }
            (if (i == current) "● " else "   ") + (if (t.incognito) "[Private] " else "") + name
        }.toMutableList()
        labels += "+ New tab"
        labels += "+ New private tab"
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Tabs (${tabs.size})")
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which < tabs.size -> switchTo(which)
                    which == tabs.size -> newTab(null, incognito = false)
                    else -> newTab(null, incognito = true)
                }
            }
            .setNegativeButton("Close this tab") { _, _ -> closeTab(current) }
            .setPositiveButton("Done", null)
            .show()
    }

    // ---------- Navigation ----------

    private fun go(input: String) {
        val target = toUrl(input) ?: return
        val tab = currentTab() ?: return
        hideKeyboard()
        address.clearFocus()
        homeView.visibility = View.GONE
        tab.webView.visibility = View.VISIBLE
        tab.webView.loadUrl(target)
        address.setText(target)
    }

    private fun toUrl(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(t)) return t
        if (!t.contains(' ') && Regex("^[^\\s/]+\\.[a-zA-Z]{2,}(:\\d+)?(/.*)?$").matches(t)) return "https://$t"
        return "https://www.google.com/search?q=" + Uri.encode(t)
    }

    private fun showHomeIfNeeded() {
        val tab = currentTab() ?: return
        if (tab.isHome) {
            renderHome()
            homeView.visibility = View.VISIBLE
            tab.webView.visibility = View.INVISIBLE
            address.setText("")
        } else {
            homeView.visibility = View.GONE
            tab.webView.visibility = View.VISIBLE
        }
    }

    private fun refreshBar() {
        val wv = currentTab()?.webView
        backBtn.alpha = if (wv?.canGoBack() == true) 1f else 0.35f
        forwardBtn.alpha = if (wv?.canGoForward() == true) 1f else 0.35f
        tabsBtn.text = tabs.size.toString()
        val url = wv?.url
        starBtn.text = if (url != null && store.isBookmarked(url)) "★" else "☆"
        starBtn.setTextColor(if (url != null && store.isBookmarked(url)) accent else Color.WHITE)
        if (!address.hasFocus() && currentTab()?.isHome == false) address.setText(url.orEmpty())
    }

    private fun handleBack() {
        if (customView != null) {
            customCallback?.onCustomViewHidden(); return
        }
        val wv = currentTab()?.webView
        if (wv != null && wv.canGoBack()) {
            wv.goBack(); return
        }
        if (currentTab()?.isHome == false) {
            wv?.loadUrl("about:blank")
            wv?.clearHistory()
            showHomeIfNeeded(); refreshBar(); return
        }
        finish()
    }

    private fun toggleBookmark() {
        val tab = currentTab() ?: return
        val url = tab.webView.url ?: return
        if (tab.isHome) return
        if (store.isBookmarked(url)) {
            store.removeBookmark(url); toast("Bookmark removed")
        } else {
            store.addBookmark(url, tab.title); toast("Bookmarked")
        }
        refreshBar()
    }

    private fun showMenu() {
        val items = arrayOf("Home", "Bookmarks", "History", "New private tab", "Copy page link", "Clear history", "Clear site data (cookies, logins)")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> { currentTab()?.webView?.apply { loadUrl("about:blank"); clearHistory() }; showHomeIfNeeded(); refreshBar() }
                    1 -> showList("Bookmarks", store.bookmarks())
                    2 -> showList("History", store.history())
                    3 -> newTab(null, incognito = true)
                    4 -> currentTab()?.webView?.url?.let { copy(it) }
                    5 -> { store.clearHistory(); toast("History cleared") }
                    6 -> AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setMessage("This signs you out of sites opened in this browser. Continue?")
                        .setPositiveButton("Clear") { _, _ ->
                            CookieManager.getInstance().removeAllCookies(null)
                            android.webkit.WebStorage.getInstance().deleteAllData()
                            tabs.forEach { it.webView.clearCache(true) }
                            toast("Site data cleared")
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            .show()
    }

    private fun showList(title: String, entries: List<Pair<String, String>>) {
        if (entries.isEmpty()) { toast("$title is empty"); return }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(entries.map { (u, t) -> t.ifBlank { u } }.toTypedArray()) { _, which -> go(entries[which].first) }
            .show()
    }

    // ---------- Links, video, downloads ----------

    private fun isPlainVideo(url: String, mime: String?): Boolean {
        val m = mime?.lowercase().orEmpty()
        if (m.startsWith("video/") || m == "application/x-mpegurl" || m == "application/vnd.apple.mpegurl") return true
        val p = url.substringBefore('?').lowercase()
        return listOf(".mp4", ".mkv", ".webm", ".m3u8", ".mov", ".avi", ".ts", ".flv", ".3gp").any { p.endsWith(it) }
    }

    private fun playInVillan(url: String) {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setClass(this, PlayerActivity::class.java))
    }

    private fun onLongPress(wv: WebView): Boolean {
        val hit = wv.hitTestResult
        val url = hit.extra ?: return false
        if (hit.type != WebView.HitTestResult.SRC_ANCHOR_TYPE && hit.type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE &&
            hit.type != WebView.HitTestResult.ANCHOR_TYPE
        ) return false
        if (!url.startsWith("http", true)) return false
        val options = mutableListOf("Open in new tab", "Copy link")
        if (isPlainVideo(url, null)) options.add(0, "Play in Villan")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(url)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Play in Villan" -> playInVillan(url)
                    "Open in new tab" -> newTab(url, currentTab()?.incognito == true)
                    "Copy link" -> copy(url)
                }
            }
            .show()
        return true
    }

    private fun onDownload(url: String, userAgent: String?, disposition: String?, mime: String?) {
        if (!url.startsWith("http", true)) {
            toast("This file can't be downloaded from here")
            return
        }
        if (isPlainVideo(url, mime)) {
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Video link")
                .setItems(arrayOf("Play in Villan", "Download")) { _, which ->
                    if (which == 0) playInVillan(url) else startDownload(url, userAgent, disposition, mime)
                }
                .show()
        } else {
            startDownload(url, userAgent, disposition, mime)
        }
    }

    private fun startDownload(url: String, userAgent: String?, disposition: String?, mime: String?) {
        runCatching {
            val name = URLUtil.guessFileName(url, disposition, mime)
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mime)
                CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                userAgent?.let { addRequestHeader("User-Agent", it) }
                setTitle(name)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            }
            (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            toast("Downloading $name")
        }.onFailure {
            Log.w(TAG, "download failed", it)
            toast("Download failed")
        }
    }

    // ---------- WebView callbacks ----------

    private inner class PageClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            val scheme = uri.scheme?.lowercase()
            if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "data" || scheme == "blob") return false
            // intent:, market:, tel:, mailto: and app links go to other apps only on a tap.
            if (request.hasGesture()) {
                runCatching {
                    val intent = if (scheme == "intent") Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).apply {
                        addCategory(Intent.CATEGORY_BROWSABLE); component = null; selector = null
                    } else Intent(Intent.ACTION_VIEW, uri)
                    startActivity(intent)
                }.onFailure { toast("No app can open this link") }
            }
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            if (view == currentTab()?.webView) {
                progress.visibility = View.VISIBLE
                reloadBtn.text = "✕"
                if (url != null && url != "about:blank") {
                    homeView.visibility = View.GONE
                    view.visibility = View.VISIBLE
                }
                refreshBar()
            }
        }

        override fun onPageFinished(view: WebView, url: String?) {
            val tab = tabs.firstOrNull { it.webView == view } ?: return
            tab.title = view.title.orEmpty()
            if (!tab.incognito && url != null && url.startsWith("http", true)) store.addHistory(url, tab.title)
            if (view == currentTab()?.webView) {
                progress.visibility = View.GONE
                reloadBtn.text = "↻"
                refreshBar()
            }
            Log.i(TAG, "page loaded")
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame && view == currentTab()?.webView) {
                toast(
                    if (request.url.scheme.equals("http", true)) "This site only offers plain http, which the app blocks. Try https://"
                    else "Page could not be loaded",
                )
            }
        }
    }

    private inner class ChromeClient : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (view == currentTab()?.webView) progress.progress = newProgress
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            tabs.firstOrNull { it.webView == view }?.title = title.orEmpty()
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            // Sites' own protected video (Widevine in WebView) is allowed; camera/microphone are not.
            val allowed = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
            runOnUiThread {
                if (allowed.isNotEmpty()) request.grant(allowed.toTypedArray()) else request.deny()
            }
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (customView != null) {
                callback.onCustomViewHidden(); return
            }
            customView = view
            customCallback = callback
            orientationBeforeFullscreen = requestedOrientation
            root.addView(view, FrameLayout.LayoutParams(-1, -1).apply { gravity = Gravity.CENTER })
            view.setBackgroundColor(Color.BLACK)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            WindowInsetsControllerCompat(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
            Log.i(TAG, "fullscreen video on")
        }

        override fun onHideCustomView() {
            val v = customView ?: return
            root.removeView(v)
            customView = null
            customCallback = null
            requestedOrientation = orientationBeforeFullscreen
            WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
            Log.i(TAG, "fullscreen video off")
        }
    }

    // ---------- Helpers / lifecycle ----------

    private fun copy(text: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", text))
        toast("Link copied")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(address.windowToken, 0)
    }

    override fun onPause() {
        super.onPause()
        tabs.forEach { it.webView.onPause() }
        CookieManager.getInstance().flush()
    }

    override fun onResume() {
        super.onResume()
        tabs.forEach { it.webView.onResume() }
    }

    override fun onDestroy() {
        tabs.forEach { (it.webView.parent as? ViewGroup)?.removeView(it.webView); it.webView.destroy() }
        tabs.clear()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "VillanBrowser"
    }
}

/** Bookmarks and history kept privately on the phone. */
private class BrowserStore(context: Context) {
    private val prefs = context.getSharedPreferences("villan_browser", Context.MODE_PRIVATE)

    private fun read(key: String): MutableList<Pair<String, String>> {
        val arr = runCatching { JSONArray(prefs.getString(key, "[]")) }.getOrDefault(JSONArray())
        return MutableList(arr.length()) { i -> arr.getJSONObject(i).let { it.optString("u") to it.optString("t") } }
    }

    private fun write(key: String, items: List<Pair<String, String>>) {
        val arr = JSONArray()
        items.forEach { (u, t) -> arr.put(JSONObject().put("u", u).put("t", t)) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    fun bookmarks() = read("bookmarks")
    fun isBookmarked(url: String) = bookmarks().any { it.first == url }
    fun addBookmark(url: String, title: String) = write("bookmarks", bookmarks().filter { it.first != url } + (url to title))
    fun removeBookmark(url: String) = write("bookmarks", bookmarks().filter { it.first != url })

    fun history() = read("history")
    fun addHistory(url: String, title: String) = write("history", (listOf(url to title) + history().filter { it.first != url }).take(200))
    fun clearHistory() = write("history", emptyList())
}
