package io.github.evilgenius79.spool

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * The whole app: one full-screen WebView on Facebook's mobile Reels page, a small
 * floating button that opens the menu, and the glue between the two.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var statusPanel: View
    private lateinit var fullscreen: FrameLayout
    private lateinit var handle: MenuHandle
    private lateinit var saveHandle: MenuHandle
    private lateinit var sendHandle: MenuHandle
    private lateinit var seekStrip: SeekStrip
    private var saver: ReelSaver? = null
    private var lastSeekAt = 0L

    private var documentStartScript: ScriptHandler? = null
    private var injectPerPage = false
    private var loadFailed = false
    private var clearHistoryOnLoad = false

    /** What the panel over the page is saying, if it is showing. */
    private enum class Status { NONE, FINDING, NO_REELS, OFFLINE }

    private var status = Status.NONE
    private var retryFindsReels = false
    private val finder = EntryFinder()
    private val handler = Handler(Looper.getMainLooper())
    @VisibleForTesting
    internal var bridgeReady = false
    private var scriptAtStart = false
    private var hintsSet = false
    private var pageReportSeen = false
    private var lastVisit: String? = null

    private var castController: CastController? = null
    private var casting = false
    private var castWarned = false
    private var lastHomeRedirect = -HOME_REDIRECT_GAP_MS

    /** A page start was announced and its address has not been noted yet (see [noteAddress]). */
    private var pageStarted = false

    /** The address last noted, to know where an in-place move came from. */
    private var pageShown: String? = null

    /** The home address was reached in place from a reels page (see [keepToReels]). */
    private var homeFromReels = false
    private var lastShareAt = -SHARE_GAP_MS

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val filePicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            fileCallback?.onReceiveValue(
                WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data),
            )
            fileCallback = null
        }

    private val breakTimer = BreakTimer(onDue = ::showBreakReminder)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            SystemBarStyle.dark(Color.TRANSPARENT),
            SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        try {
            setContentView(R.layout.activity_main)
        } catch (e: RuntimeException) {
            // Inflating a WebView fails while Android System WebView is missing or updating.
            Toast.makeText(this, R.string.no_webview, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        root = findViewById(R.id.root)
        web = findViewById(R.id.web)
        progress = findViewById(R.id.progress)
        statusPanel = findViewById(R.id.status_panel)
        fullscreen = findViewById(R.id.fullscreen)
        handle = MenuHandle(findViewById(R.id.handle), root, prefs.menuSpot) { showMenu() }
        saveHandle = MenuHandle(findViewById(R.id.save), root, prefs.saveSpot) { saveReel() }
        sendHandle = MenuHandle(findViewById(R.id.send), root, prefs.sendSpot) { sendReel() }
        seekStrip = findViewById(R.id.seek)
        (root as SeekLayout).strip = seekStrip
        (root as SeekLayout).listener = seekListener
        showSaveButton()

        applyInsets()
        setUpWeb()
        setUpBack()
        findViewById<View>(R.id.status_retry).setOnClickListener {
            if (retryFindsReels) goToReels(forget = true) else web.reload()
        }
        findViewById<View>(R.id.status_diagnostics).setOnClickListener { showDiagnostics() }

        Diagnostics.log("app start ${BuildConfig.VERSION_NAME}, restored=${savedInstanceState != null}")
        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) {
            val link = incomingUrl(intent)
            if (link != null) web.loadUrl(link) else goToReels()
        }
        breakTimer.configure(prefs.breakMinutes)
        if (!prefs.seenIntro) showIntro()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val url = incomingUrl(intent)
        when {
            url != null -> {
                stopFinding()
                web.loadUrl(url)
            }
            intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_SEND ->
                Toast.makeText(this, R.string.not_a_facebook_link, Toast.LENGTH_SHORT).show()
        }
    }

    /** A Facebook link handed over by another app, either opened or shared as text. */
    private fun incomingUrl(intent: Intent?): String? = when (intent?.action) {
        Intent.ACTION_VIEW -> Links.fromIncoming(intent.dataString)
        Intent.ACTION_SEND -> Links.fromIncoming(intent.getStringExtra(Intent.EXTRA_TEXT))
        else -> null
    }

    override fun onStart() {
        super.onStart()
        if (!::web.isInitialized) return
        web.onResume()
        web.evaluateJavascript(PageScript.FOREGROUND, null)
        applyKeepAwake()
        breakTimer.start()
    }

    override fun onStop() {
        if (::web.isInitialized) {
            // Belt and braces: pause the reel ourselves so no sound carries on in the background.
            web.evaluateJavascript(PageScript.BACKGROUND, null)
            web.onPause()
            CookieManager.getInstance().flush()
            breakTimer.stop()
        }
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::web.isInitialized) web.saveState(outState)
    }

    override fun onDestroy() {
        fileCallback?.onReceiveValue(null)
        fileCallback = null
        handler.removeCallbacksAndMessages(null)
        castController?.release()
        saver?.close()
        if (::web.isInitialized) {
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        super.onDestroy()
    }

    // ---- window ---------------------------------------------------------------------

    /** Keep the page clear of the status bar, navigation bar, cutouts and keyboard. */
    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun applyKeepAwake() {
        if (prefs.keepAwake) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /**
     * Back closes a full-screen video, then steps back through the page's history, then
     * leaves the app. The site keeps an open sheet (comments, share) as its own history
     * entry (`/reel/#` on top of `/reel/`), so one step back is what closes a sheet.
     */
    private fun setUpBack() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when {
                        customView != null -> exitFullscreen()
                        web.canGoBack() -> web.goBack()
                        else -> finish()
                    }
                }
            },
        )
    }

    // ---- web view -------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUpWeb() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // Reels autoplay, and "start with sound" unmutes them without a tap.
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(false)
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            userAgentString = Links.browserUserAgent(userAgentString)
        }
        web.setBackgroundColor(Color.BLACK)
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.isVerticalScrollBarEnabled = false
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }
        presentAsBrowser()

        web.webViewClient = Client()
        web.webChromeClient = Chrome()
        // No downloads inside the app; a real file link goes to the browser.
        web.setDownloadListener { url, _, _, _, _ ->
            if (url.startsWith("https://")) openExternal(url, browserOnly = true)
        }

        installBridge()
        installScript()
    }

    /**
     * Makes the client hints agree with the Chrome-style user agent set above: the
     * "Android WebView" brand becomes Chrome's, and the device name is left out, as it
     * is from the agent. Facebook asks for the model hint and treats some device names
     * as desktops (see [Links.browserUserAgent]).
     */
    private fun presentAsBrowser() {
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
            val current = WebSettingsCompat.getUserAgentMetadata(web.settings)
            val brands = current.brandVersionList.map { brand ->
                if (brand.brand == "Android WebView") {
                    UserAgentMetadata.BrandVersion.Builder(brand).setBrand("Google Chrome").build()
                } else {
                    brand
                }
            }
            WebSettingsCompat.setUserAgentMetadata(
                web.settings,
                UserAgentMetadata.Builder(current).setBrandVersionList(brands).setModel("").build(),
            )
            hintsSet = true
        } catch (e: RuntimeException) {
            // An unusual WebView build; the defaults still work.
            Log.w(TAG, "Could not set client hints", e)
        }
    }

    /** Lets the injected script reach the app. Only Facebook's own origins get the object. */
    private fun installBridge() {
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.addWebMessageListener(web, "spoolNative", SCRIPT_ORIGINS) {
                        _, message, _, isMainFrame, _ ->
                    if (isMainFrame) onPageMessage(message.data)
                }
                bridgeReady = true
                Log.d(TAG, "Page bridge installed")
            } else {
                Log.w(TAG, "This WebView has no web message listener; copy and share are the page's own")
            }
        } catch (e: RuntimeException) {
            // Without the bridge, copy and share fall back to whatever the page can do.
            Log.w(TAG, "Could not install the page bridge", e)
        }
    }

    /** (Re)registers the page script with the current settings baked in. */
    private fun installScript() {
        val script = PageScript.build(this, prefs, casting)
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                documentStartScript?.remove()
                documentStartScript =
                    WebViewCompat.addDocumentStartJavaScript(web, script, SCRIPT_ORIGINS)
                injectPerPage = false
                scriptAtStart = true
                Log.d(TAG, "Page script registered at document start")
                return
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not register the page script at document start", e)
        }
        Log.d(TAG, "Page script will be injected per page")
        injectPerPage = true
    }

    /** Older WebViews cannot run a script at document start; inject it per page instead. */
    private fun injectIfNeeded(url: String?) {
        if (!injectPerPage || url == null) return
        val page = Links.parse(url) ?: return
        if (page.scheme == "https" && Links.isInternalHost(page.host)) {
            web.evaluateJavascript(PageScript.build(this, prefs, casting), null)
        }
    }

    private fun settingsChanged() {
        installScript()
        web.evaluateJavascript(PageScript.update(prefs, casting), null)
        applyKeepAwake()
        breakTimer.configure(prefs.breakMinutes)
        showSaveButton()
    }

    // ---- saving the reel on screen --------------------------------------------------

    /** Shows or hides the save button, the Messenger button and the seek bar. */
    private fun showSaveButton() {
        saveHandle.view.isVisible = prefs.saveButton && customView == null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        sendHandle.view.isVisible = prefs.messengerButton && customView == null
        showSeekBar()
    }

    // ---- seek bar -------------------------------------------------------------------

    private fun showSeekBar() {
        val on = prefs.seekBar && customView == null && seekStrip.hasReel
        seekStrip.isVisible = on
        (root as SeekLayout).seekEnabled = on
    }

    /** The page saying where playback is; a duration of zero means no reel is on screen. */
    private fun onReelTime(message: JSONObject) {
        seekStrip.report(
            position = message.optDouble("pos", 0.0).toFloat(),
            duration = message.optDouble("dur", 0.0).toFloat(),
            playing = message.optBoolean("playing"),
            rate = message.optDouble("rate", 1.0).toFloat(),
        )
        showSeekBar()
    }

    private val seekListener = object : SeekLayout.Listener {
        override fun onSeek(fraction: Float, last: Boolean) {
            // While the finger moves, a few seeks a second are plenty; the last always goes.
            val now = SystemClock.elapsedRealtime()
            if (!last && now - lastSeekAt < SEEK_GAP_MS) return
            lastSeekAt = now
            web.evaluateJavascript(PageScript.seek(fraction), null)
        }
    }

    // ---- sending the reel on screen to Messenger ------------------------------------

    /**
     * Hands the reel's public link to the Messenger app, which shows its own list of
     * chats to send it to. Spool never sees the chats or sends anything itself.
     */
    private fun sendReel() {
        web.evaluateJavascript(PageScript.CURRENT) { value -> onReelToSend(decodeJsString(value)) }
    }

    @VisibleForTesting
    internal fun onReelToSend(answer: String?) {
        val id = try {
            JSONObject(answer ?: "").optString("id")
        } catch (e: JSONException) {
            ""
        }
        val link = Links.reelLink(id)
        if (link == null) {
            Diagnostics.log("send: no id for the reel on screen")
            Toast.makeText(this, R.string.no_reel_to_send, Toast.LENGTH_LONG).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
        try {
            startActivity(Intent(send).setPackage(MESSENGER_PACKAGE))
            Diagnostics.log("send: handed to Messenger")
        } catch (e: ActivityNotFoundException) {
            // No Messenger on this phone: offer every app that takes a link instead.
            Diagnostics.log("send: no Messenger, showing the share sheet")
            Toast.makeText(this, R.string.no_messenger, Toast.LENGTH_SHORT).show()
            try {
                startActivity(Intent.createChooser(send, null))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, R.string.no_app_for_link, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Asks the page which video file the reel on screen plays, and saves that file to
     * Movies/Spool. The address must be a plain https file on Facebook's CDN, the same
     * test as for casting; whatever else a page might answer is not fetched.
     */
    private fun saveReel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        web.evaluateJavascript(PageScript.CURRENT) { value -> onReelToSave(decodeJsString(value)) }
    }

    @VisibleForTesting
    @RequiresApi(Build.VERSION_CODES.Q)
    internal fun onReelToSave(answer: String?) {
        val reel = try {
            JSONObject(answer ?: "")
        } catch (e: JSONException) {
            null
        }
        val file = reel?.optString("file").orEmpty()
        if (!Links.isCastable(file)) {
            Diagnostics.log("save: no file for the reel on screen")
            Toast.makeText(this, R.string.no_reel_to_save, Toast.LENGTH_SHORT).show()
            return
        }
        val id = reel?.optString("id").orEmpty().ifEmpty { null }
        val saver = saver ?: ReelSaver(this, { web.settings.userAgentString }, saveListener).also { saver = it }
        val message = when (saver.save(file, id)) {
            ReelSaver.Start.STARTED -> {
                Diagnostics.log("save: started ${Links.redact(file)}")
                getString(R.string.saving)
            }
            ReelSaver.Start.ALREADY_SAVED -> getString(R.string.already_saved, ReelSaver.FOLDER)
            ReelSaver.Start.ALREADY_SAVING -> getString(R.string.already_saving)
            ReelSaver.Start.BAD_ADDRESS -> getString(R.string.no_reel_to_save)
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private val saveListener = object : ReelSaver.Listener {
        override fun onSaveProgress(waiting: Int, fraction: Float?) {
            val ring = findViewById<CircularProgressIndicator>(R.id.save_progress)
            if (waiting == 0) {
                ring.isVisible = false
                return
            }
            if (fraction != null) {
                ring.setProgressCompat((fraction * 100).toInt(), true)
            } else if (!ring.isVisible) {
                // Only while hidden: the indicator refuses to turn indeterminate on screen.
                ring.isIndeterminate = true
            }
            ring.isVisible = true
        }

        override fun onSaved(name: String, bytes: Long) {
            Diagnostics.log("save: done, ${bytes / 1024} KB")
            Toast.makeText(this@MainActivity, getString(R.string.saved, ReelSaver.FOLDER), Toast.LENGTH_SHORT).show()
        }

        override fun onSaveFailed(reason: String) {
            Diagnostics.log("save: failed, $reason")
            Toast.makeText(this@MainActivity, getString(R.string.save_failed, reason), Toast.LENGTH_LONG).show()
        }
    }

    @VisibleForTesting
    internal fun onPageMessage(data: String?) {
        val message = try {
            JSONObject(data ?: return)
        } catch (e: JSONException) {
            return
        }
        when (message.optString("t")) {
            "copy" -> {
                val text = message.optString("text").take(MAX_SHARED_CHARS)
                if (text.isBlank()) return
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
                // Android 13 and later show their own "copied" confirmation.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
                }
            }

            "share" -> {
                val text = listOf(message.optString("text"), message.optString("url"))
                    .filter { it.isNotBlank() }.joinToString("\n").take(MAX_SHARED_CHARS)
                val now = SystemClock.elapsedRealtime()
                if (text.isBlank() || now - lastShareAt < SHARE_GAP_MS) return
                lastShareAt = now
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text)
                startActivity(Intent.createChooser(send, null))
            }

            "page" -> onPageReport(message)

            "note" -> Diagnostics.note(message.optString("text"))

            "reel" -> onReelForCast(message)

            "time" -> onReelTime(message)
        }
    }

    /** spool.js says what the page turned out to hold; the finder decides what to do. */
    private fun onPageReport(page: JSONObject) {
        pageReportSeen = true
        // A decoded reel, a video element on screen, or Facebook's reel players in the page.
        val hasReel = page.optBoolean("ok") || page.optJSONArray("list").anyOnScreen() ||
            page.optInt("players") > 0
        val ids = page.optJSONArray("ids").strings()
        Diagnostics.log(
            "page reel=$hasReel after ${page.optInt("ms")}ms ids=${ids.size} " +
                Diagnostics.formatPage(page),
        )
        carryOut(finder.onPage(page.optString("url"), hasReel, ids))
    }

    private fun JSONArray?.anyOnScreen(): Boolean {
        if (this == null) return false
        for (i in 0 until length()) if (optJSONObject(i)?.optBoolean("on") == true) return true
        return false
    }

    private fun JSONArray?.strings(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).map { optString(it) }.filter { it.isNotEmpty() }
    }

    /** While casting, each new reel on the phone is sent on to the TV. */
    private fun onReelForCast(reel: JSONObject) {
        if (!casting) return
        val source = reel.optString("src")
        if (Links.isCastable(source)) {
            Diagnostics.log("cast: sending reel from ${Links.redact(source)}")
            castController?.play(
                url = source,
                title = reel.optString("title").ifBlank { getString(R.string.cast_default_title) },
                positionSeconds = reel.optDouble("pos", 0.0),
            )
        } else {
            Diagnostics.log("cast: reel has no castable file (${source.substringBefore(':').take(8)})")
            if (!castWarned) {
                castWarned = true
                Toast.makeText(this, R.string.cast_unsupported, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun onCastChanged() {
        val now = castController?.isCasting == true
        if (now == casting) return
        casting = now
        castWarned = false
        Diagnostics.log(if (now) "cast: connected to ${castController?.deviceName}" else "cast: disconnected")
        installScript()
        web.evaluateJavascript(PageScript.update(prefs, casting), null)
    }

    private fun isLoggedIn(): Boolean =
        Links.isLoggedIn(CookieManager.getInstance().getCookie(Links.REELS_URL))

    /**
     * Notes each address the page takes, and whether it got there by loading a page or
     * by changing its own address in place (history.pushState and the like).
     *
     * WebView tells the two apart by order: a loaded page is announced by onPageStarted
     * before its doUpdateVisitedHistory, an in-place change never is (its own source,
     * AwWebContentsObserver.didFinishNavigationInPrimaryMainFrame: "OnPageStarted is not
     * called for in-page navigations").
     */
    private fun noteAddress(url: String?) {
        val inPlace = !pageStarted
        pageStarted = false
        val from = pageShown
        pageShown = url
        val stays = Links.isHomeFeed(url) && inPlace &&
            (Links.isReelsPage(from) || (homeFromReels && Links.isHomeFeed(from)))
        if (stays && !homeFromReels) {
            Diagnostics.log("stay: the reels page moved to the home address in place")
            web.postDelayed({ logPageAfterStay() }, STAY_REPORT_MS)
        }
        homeFromReels = stays
    }

    /** What the page shows once it has settled at the home address, for the report. */
    private fun logPageAfterStay() {
        if (!homeFromReels || isDestroyed) return
        web.evaluateJavascript(PageScript.AFTER_STAY) { value ->
            val line = try {
                decodeJsString(value)?.let { JSONObject(it) }?.let { seen ->
                    val page = seen.optJSONObject("page")?.let { Diagnostics.formatPage(it) } ?: "no page script"
                    "inputs=${seen.optInt("inputs")} mentions comments=${seen.optBoolean("comment")}\n  $page"
                }
            } catch (e: JSONException) {
                null
            }
            if (line != null) Diagnostics.log("after stay: $line")
        }
    }

    /**
     * This is a Reels app: once signed in, the home feed is swapped for Reels. That is
     * for arriving at the home feed as a page, after signing in or by a link.
     *
     * It is not for Facebook's own page changing its address to the home address without
     * loading anything, while reels are showing. That is what its Comment button does
     * (from a phone's log, 30 December 2026: tapping Comment moved the address from
     * /reel/ to m.facebook.com/ with no page start), and swapping then threw the person
     * out of the reel they were commenting on and into a freshly loaded feed.
     */
    private fun keepToReels(url: String?) {
        if (!Links.isHomeFeed(url)) return
        if (homeFromReels) return
        if (finder.isActive) return // the finder may load the home feed on purpose
        val now = SystemClock.elapsedRealtime()
        if (now - lastHomeRedirect < HOME_REDIRECT_GAP_MS) return // never loop
        if (isLoggedIn()) {
            lastHomeRedirect = now
            web.post { goToReels() }
        }
    }

    /**
     * Opens Reels as a fresh start: earlier pages (log-in steps, the home feed) are
     * dropped from history so Back leaves the app instead of bouncing through them.
     *
     * Which address shows reels differs between signed-in and signed-out Facebook, so
     * this starts a search ([EntryFinder]) beginning with the one that worked last time.
     */
    private fun goToReels(forget: Boolean = false) {
        clearHistoryOnLoad = true
        if (!bridgeReady) {
            // No way to hear back from the page on this WebView: load and hope.
            hideStatus()
            web.loadUrl(Links.REELS_URL)
            return
        }
        val loggedIn = isLoggedIn()
        if (forget) prefs.forgetEntry(loggedIn)
        Diagnostics.log("finder: start, signedIn=$loggedIn, remembered=${Links.redact(prefs.entry(loggedIn))}")
        carryOut(finder.start(prefs.entry(loggedIn), prefs.entryViaId(loggedIn)))
    }

    private fun carryOut(step: EntryFinder.Step?) {
        when (step) {
            null -> Unit
            is EntryFinder.Step.Load -> {
                Diagnostics.log("finder: try ${step.attempt}: ${Links.redact(step.url)}")
                showStatus(Status.FINDING, getString(R.string.finding_detail, step.attempt))
                web.loadUrl(step.url)
                handler.removeCallbacks(finderWatchdog)
                handler.removeCallbacks(idLookup)
                handler.postDelayed(finderWatchdog, FINDER_PAGE_TIMEOUT_MS)
                if (step.lookForIds) handler.postDelayed(idLookup, ID_LOOKUP_DELAY_MS)
            }

            is EntryFinder.Step.Found -> {
                Diagnostics.log("finder: reels found via ${Links.redact(step.entry)}, viaId=${step.viaId}")
                prefs.rememberEntry(isLoggedIn(), step.entry, step.viaId)
                stopFinding()
            }

            EntryFinder.Step.ShowPage -> {
                Diagnostics.log("finder: Facebook showed another page; leaving it up")
                stopFinding()
            }

            EntryFinder.Step.GiveUp -> {
                Diagnostics.log("finder: gave up")
                prefs.forgetEntry(isLoggedIn())
                handler.removeCallbacks(finderWatchdog)
                handler.removeCallbacks(idLookup)
                retryFindsReels = true
                showStatus(Status.NO_REELS, getString(R.string.no_reels_detail))
            }
        }
    }

    private fun stopFinding() {
        finder.cancel()
        handler.removeCallbacks(finderWatchdog)
        handler.removeCallbacks(idLookup)
        if (status == Status.FINDING) hideStatus()
    }

    /** A page that never reported back counts as one without reels. */
    private val finderWatchdog = Runnable {
        if (!finder.isActive) return@Runnable
        if (!pageReportSeen) {
            // The bridge is not delivering at all, so no page can be judged. Show the page.
            Diagnostics.log("finder: no page report ever arrived; showing the page as is")
            stopFinding()
        } else {
            Diagnostics.log("finder: no report from ${Links.redact(web.url)}")
            carryOut(finder.onPage(web.url.orEmpty(), hasReel = false, ids = emptyList()))
        }
    }

    /** On a page loaded only for the reel ids it mentions, read them without the long wait. */
    private val idLookup = Runnable {
        if (!finder.isActive) return@Runnable
        web.evaluateJavascript(PageScript.IDS) { value ->
            val ids = try {
                JSONArray(decodeJsString(value) ?: "[]").strings()
            } catch (e: JSONException) {
                emptyList()
            }
            Diagnostics.log("finder: ids on page: ${ids.size}")
            carryOut(finder.onIds(ids))
        }
    }

    /** evaluateJavascript hands back a JSON-encoded value; this unwraps a string result. */
    private fun decodeJsString(value: String?): String? = try {
        JSONTokener(value ?: "null").nextValue() as? String
    } catch (e: JSONException) {
        null
    }

    private fun showStatus(next: Status, detail: CharSequence?) {
        status = next
        findViewById<TextView>(R.id.status_title).setText(
            when (next) {
                Status.FINDING -> R.string.finding_title
                Status.NO_REELS -> R.string.no_reels_title
                else -> R.string.error_title
            },
        )
        findViewById<TextView>(R.id.status_detail).text = detail
        findViewById<CircularProgressIndicator>(R.id.status_progress).isVisible = next == Status.FINDING
        findViewById<View>(R.id.status_buttons).isVisible = next != Status.FINDING
        statusPanel.isVisible = next != Status.NONE
    }

    private fun hideStatus() {
        status = Status.NONE
        statusPanel.isVisible = false
    }

    private fun openExternal(url: String, browserOnly: Boolean = false) {
        val view = Intent(Intent.ACTION_VIEW, url.toUri())
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (browserOnly) {
            // Resolve against "any https page" so only web browsers match, not apps that
            // claim facebook.com links (the Facebook app, or Spool itself).
            view.selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null))
                .addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            startActivity(view)
        } catch (e: ActivityNotFoundException) {
            if (browserOnly) {
                openExternal(url)
            } else {
                Toast.makeText(this, R.string.no_app_for_link, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Opens the current page in the phone's browser (never back in this app). */
    private fun openInBrowser() = openExternal(web.url ?: Links.REELS_URL, browserOnly = true)

    private fun logOut() {
        CookieManager.getInstance().removeAllCookies {
            WebStorage.getInstance().deleteAllData()
            web.clearCache(true)
            goToReels()
        }
    }

    private inner class Client : WebViewClient() {

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val route = Links.route(
                url = request.url.toString(),
                mainFrame = request.isForMainFrame,
                userInitiated = request.hasGesture() || request.isRedirect,
            )
            if (request.isForMainFrame) {
                if (route != Links.Route.Allow) {
                    Diagnostics.log("route ${route::class.simpleName}: ${Links.redact(request.url.toString())}")
                }
                // The person tapped something: whatever they chose wins over the search.
                if (request.hasGesture()) stopFinding()
            }
            return when (route) {
                Links.Route.Allow -> false
                Links.Route.Block -> true
                is Links.Route.Load -> {
                    view.loadUrl(route.url)
                    true
                }

                is Links.Route.External -> {
                    openExternal(route.url, route.browserOnly)
                    true
                }
            }
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            Diagnostics.log("start ${Links.redact(url)}")
            loadFailed = false
            pageStarted = true
            // A new page: whatever reel the bar was showing is gone.
            seekStrip.report(0f, 0f, playing = false, rate = 1f)
            showSeekBar()
            injectIfNeeded(url)
        }

        override fun onPageFinished(view: WebView, url: String?) {
            Diagnostics.log("finish ${Links.redact(url)}")
            if (!loadFailed && status == Status.OFFLINE) hideStatus()
            if (clearHistoryOnLoad) {
                clearHistoryOnLoad = false
                view.clearHistory()
            }
            injectIfNeeded(url)
            keepToReels(url)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            val visit = Links.redact(url)
            if (visit != lastVisit) {
                lastVisit = visit
                Diagnostics.log("visit $visit")
            }
            noteAddress(url)
            keepToReels(url)
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse,
        ) {
            if (request.isForMainFrame) {
                Diagnostics.log("http ${errorResponse.statusCode} ${Links.redact(request.url.toString())}")
            }
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError,
        ) {
            if (!request.isForMainFrame) return
            Diagnostics.log("error ${error.errorCode} ${error.description} ${Links.redact(request.url.toString())}")
            loadFailed = true
            retryFindsReels = finder.isActive
            finder.cancel()
            handler.removeCallbacks(finderWatchdog)
            handler.removeCallbacks(idLookup)
            showStatus(Status.OFFLINE, error.description)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // The page's process crashed or was killed for memory. The WebView is unusable
            // now, so start the screen afresh instead of letting the app die with it.
            Diagnostics.log("page process gone, crashed=${detail.didCrash()}")
            recreate()
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {

        /** JavaScript errors go into the diagnostics log. */
        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                Diagnostics.console(message.message(), message.sourceId(), message.lineNumber())
            }
            return false
        }

        override fun onProgressChanged(view: WebView, newProgress: Int) {
            progress.setProgressCompat(newProgress, true)
            progress.isVisible = newProgress in 1..99
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (customView != null) {
                callback.onCustomViewHidden()
                return
            }
            customView = view
            customViewCallback = callback
            fullscreen.addView(
                view,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            fullscreen.isVisible = true
            handle.view.isVisible = false
            saveHandle.view.isVisible = false
            sendHandle.view.isVisible = false
            showSeekBar()
            WindowCompat.getInsetsController(window, root).apply {
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }

        override fun onHideCustomView() = exitFullscreen()

        override fun onShowFileChooser(
            webView: WebView,
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: FileChooserParams,
        ): Boolean {
            fileCallback?.onReceiveValue(null)
            fileCallback = filePathCallback
            return try {
                filePicker.launch(fileChooserParams.createIntent())
                true
            } catch (e: ActivityNotFoundException) {
                fileCallback = null
                false
            }
        }

        /** The app asks for no camera, microphone or location permission, so neither can the page. */
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()

        /** Replaces the grey "play" placeholder WebView draws before a video has a frame. */
        override fun getDefaultVideoPoster(): Bitmap =
            createBitmap(1, 1)
    }

    private fun exitFullscreen() {
        val view = customView ?: return
        fullscreen.removeView(view)
        fullscreen.isVisible = false
        handle.view.isVisible = true
        showSaveButton()
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        WindowCompat.getInsetsController(window, root).show(WindowInsetsCompat.Type.systemBars())
    }

    // ---- menu and dialogs -----------------------------------------------------------

    private fun showMenu() {
        MenuSheet(
            activity = this,
            prefs = prefs,
            loggedIn = isLoggedIn(),
            castDevice = castController?.deviceName,
            onAction = { action ->
                when (action) {
                    MenuSheet.Action.REELS -> goToReels()
                    MenuSheet.Action.CAST -> openCast()
                    MenuSheet.Action.DIAGNOSTICS -> showDiagnostics()
                    MenuSheet.Action.RELOAD -> web.reload()
                    MenuSheet.Action.BROWSER -> openInBrowser()
                    MenuSheet.Action.LOG_IN -> {
                        stopFinding()
                        web.loadUrl(Links.LOGIN_URL)
                    }
                    MenuSheet.Action.LOG_OUT -> confirmLogOut()
                    MenuSheet.Action.ABOUT -> showAbout()
                }
            },
            onSettingsChanged = ::settingsChanged,
        ).show()
    }

    private fun openCast() {
        val controller = castController ?: CastController(this, ::onCastChanged).also { castController = it }
        controller.open()
    }

    /**
     * Everything needed to work out why a page is not showing reels, as text the person
     * can copy or share. Built on demand; see [Diagnostics] for what is and is not in it.
     */
    private fun showDiagnostics() {
        web.evaluateJavascript(PageScript.DESCRIBE) { value ->
            val page = try {
                decodeJsString(value)?.let { Diagnostics.formatPage(JSONObject(it)) }
            } catch (e: JSONException) {
                null
            }
            if (!isFinishing && !isDestroyed) showDiagnosticsReport(buildReport(page))
        }
    }

    @VisibleForTesting
    internal fun buildReport(page: String?): String = buildString {
        val webView = try {
            WebViewCompat.getCurrentWebViewPackage(this@MainActivity)
        } catch (e: RuntimeException) {
            null
        }
        val loggedIn = isLoggedIn()
        appendLine("Spool ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("WebView ${webView?.packageName} ${webView?.versionName}")
        appendLine("Agent ${web.settings.userAgentString}")
        appendLine("Signed in: $loggedIn. Bridge: $bridgeReady. Script at page start: $scriptAtStart. Page reports seen: $pageReportSeen. Hints set: $hintsSet")
        appendLine(
            "Sound ${prefs.startWithSound}, advance ${prefs.autoAdvance}, clear ${prefs.clearView}, skip ads ${prefs.skipSponsored}, awake ${prefs.keepAwake}, " +
                "save button ${prefs.saveButton}, messenger button ${prefs.messengerButton}, seek bar ${prefs.seekBar}, " +
                "break ${prefs.breakMinutes}, casting $casting",
        )
        appendLine("Remembered entry: ${Links.redact(prefs.entry(loggedIn))} viaId=${prefs.entryViaId(loggedIn)}")
        appendLine("Finder active: ${finder.isActive}. Panel: $status")
        appendLine()
        appendLine("PAGE NOW")
        appendLine(page ?: "address=${Links.redact(web.url)} (no page script here)")
        appendLine()
        appendLine("LOG")
        append(Diagnostics.dump())
    }

    private fun showDiagnosticsReport(report: String) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val text = TextView(this).apply {
            text = report
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(pad, pad, pad, pad)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.diagnostics_title)
            .setView(ScrollView(this).apply { addView(text) })
            .setPositiveButton(R.string.diagnostics_copy) { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(getString(R.string.diagnostics_title), report))
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton(R.string.diagnostics_share) { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, report)
                startActivity(Intent.createChooser(send, null))
            }
            .setNegativeButton(R.string.diagnostics_close, null)
            .show()
    }

    private fun confirmLogOut() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.log_out_title)
            .setMessage(R.string.log_out_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.log_out_confirm) { _, _ -> logOut() }
            .show()
    }

    private fun showAbout() {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.about_title, BuildConfig.VERSION_NAME))
            .setMessage(R.string.about_message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showIntro() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.intro_title)
            .setMessage(R.string.intro_message)
            .setCancelable(false)
            .setPositiveButton(R.string.intro_confirm) { _, _ -> prefs.seenIntro = true }
            .show()
    }

    private fun showBreakReminder(minutes: Int) {
        if (isFinishing || isDestroyed) return
        web.evaluateJavascript(PageScript.BACKGROUND, null)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.break_title)
            .setMessage(resources.getQuantityString(R.plurals.break_message, minutes, minutes))
            .setNegativeButton(R.string.break_stop) { _, _ -> finish() }
            .setPositiveButton(R.string.break_continue, null)
            .setOnDismissListener {
                if (!isFinishing) web.evaluateJavascript(PageScript.FOREGROUND, null)
            }
            .show()
    }

    companion object {
        private const val TAG = "Spool"

        /** Where the page script and the native bridge are available. */
        val SCRIPT_ORIGINS = setOf("https://*.facebook.com", "https://facebook.com")
        const val HOME_REDIRECT_GAP_MS = 15_000L

        /** How long after staying put the page is described for the report. */
        const val STAY_REPORT_MS = 1_500L
        const val MAX_SHARED_CHARS = 4000
        const val SHARE_GAP_MS = 1000L

        /** At most this often is the page asked to seek while a finger is still dragging. */
        const val SEEK_GAP_MS = 120L

        /** Facebook's Messenger app. It takes a shared link and shows its list of chats. */
        const val MESSENGER_PACKAGE = "com.facebook.orca"

        /** Longer than the page script's own 25 s limit for reporting. */
        const val FINDER_PAGE_TIMEOUT_MS = 40_000L
        const val ID_LOOKUP_DELAY_MS = 4_000L
    }
}
