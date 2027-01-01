package io.github.evilgenius79.spool

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Starts the real activity on the JVM (Robolectric) with a stand-in WebView. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MainActivityTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun skipIntro() {
        Prefs(app).seenIntro = true
    }

    private fun launch(intent: Intent? = null): MainActivity {
        val controller = if (intent == null) {
            Robolectric.buildActivity(MainActivity::class.java)
        } else {
            Robolectric.buildActivity(MainActivity::class.java, intent)
        }
        return controller.setup().get()
    }

    private fun MainActivity.web(): WebView = findViewById(R.id.web)

    private fun request(url: String, gesture: Boolean = true, mainFrame: Boolean = true) =
        object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse(url)
            override fun isForMainFrame() = mainFrame
            override fun isRedirect() = false
            override fun hasGesture() = gesture
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }

    @Test
    fun opensStraightIntoReels() {
        val activity = launch()
        assertEquals(Links.REELS_URL, shadowOf(activity.web()).lastLoadedUrl)
        assertTrue(activity.web().settings.javaScriptEnabled)
        assertFalse(activity.web().settings.mediaPlaybackRequiresUserGesture)
        assertFalse(activity.web().settings.allowFileAccess)
        assertFalse(activity.web().settings.userAgentString.contains("; wv"))
    }

    @Test
    fun firstRunShowsTheIntroOnce() {
        Prefs(app).seenIntro = false
        launch()
        val intro = ShadowDialog.getLatestDialog()
        assertNotNull(intro)
        assertTrue(intro.isShowing)
        (intro as androidx.appcompat.app.AlertDialog)
            .getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(Prefs(app).seenIntro)
    }

    @Test
    fun aReelLinkOpenedFromAnotherAppLoadsThatReel() {
        val link = "https://www.facebook.com/reel/29534704626187303/?mibextid=k7lLrc"
        val activity = launch(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
        assertEquals(link, shadowOf(activity.web()).lastLoadedUrl)
    }

    @Test
    fun aSharedReelLinkLoadsAndOtherSharedTextDoesNot() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val web = controller.get().web()
        controller.newIntent(
            Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "watch this https://fb.watch/abc123/"),
        )
        assertEquals("https://fb.watch/abc123/", shadowOf(web).lastLoadedUrl)

        controller.newIntent(
            Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "https://evil.example/reel/1"),
        )
        assertEquals("https://fb.watch/abc123/", shadowOf(web).lastLoadedUrl)
    }

    @Test
    fun anUntrustedLinkOnLaunchFallsBackToReels() {
        val activity = launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://facebook.com@evil.example/reel/1")))
        assertEquals(Links.REELS_URL, shadowOf(activity.web()).lastLoadedUrl)
    }

    @Test
    fun navigationIsRoutedByTheClient() {
        val activity = launch()
        val web = activity.web()
        val client = shadowOf(web).webViewClient

        assertFalse(client.shouldOverrideUrlLoading(web, request("https://m.facebook.com/reel/123/")))
        assertNull(shadowOf(app).nextStartedActivity)

        // "Open app" must neither navigate nor launch anything.
        assertTrue(client.shouldOverrideUrlLoading(web, request("https://m.facebook.com/mobile/android/fblox_open_app/?surface=reels")))
        assertTrue(client.shouldOverrideUrlLoading(web, request("intent://www_link?url=https%3A%2F%2Fm.facebook.com%2Freel%2F")))
        assertNull(shadowOf(app).nextStartedActivity)

        // A tapped outside link leaves for the browser.
        assertTrue(client.shouldOverrideUrlLoading(web, request("https://example.com/story")))
        val started = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://example.com/story", started.dataString)

        // A link wrapped in Facebook's redirector goes straight to its target.
        assertTrue(client.shouldOverrideUrlLoading(web, request("https://l.facebook.com/l.php?u=https%3A%2F%2Fexample.com%2Fstory&h=AT0")))
        assertEquals("https://example.com/story", shadowOf(app).nextStartedActivity.dataString)

        // A redirector link with no readable target may only go to a browser.
        assertTrue(client.shouldOverrideUrlLoading(web, request("https://l.facebook.com/l.php?h=AT0")))
        val browserOnly = shadowOf(app).nextStartedActivity
        assertEquals("https://l.facebook.com/l.php?h=AT0", browserOnly.dataString)
        assertEquals("https:", browserOnly.selector!!.dataString)

        // The same link without a tap goes nowhere.
        assertTrue(client.shouldOverrideUrlLoading(web, request("https://example.com/popup", gesture = false)))
        assertNull(shadowOf(app).nextStartedActivity)

        // In-app video deep links are rewritten to the web reel.
        assertTrue(client.shouldOverrideUrlLoading(web, request("fb://fullscreen_video/1880168286656615")))
        assertEquals("https://m.facebook.com/reel/1880168286656615/", shadowOf(web).lastLoadedUrl)
    }

    @Test
    fun menuOpensAndSettingsStick() {
        val activity = launch()
        activity.findViewById<View>(R.id.handle).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val sheet = ShadowDialog.getLatestDialog() as BottomSheetDialog
        assertTrue(sheet.isShowing)
        assertEquals(
            activity.getString(R.string.status_signed_out),
            sheet.findViewById<TextView>(R.id.menu_status)!!.text.toString(),
        )
        assertEquals(
            activity.getString(R.string.menu_log_in),
            sheet.findViewById<TextView>(R.id.menu_account)!!.text.toString(),
        )
        assertEquals(
            activity.getString(R.string.cast_off),
            sheet.findViewById<TextView>(R.id.menu_cast_value)!!.text.toString(),
        )
        assertNotNull(sheet.findViewById<View>(R.id.menu_diagnostics))

        val prefs = Prefs(app)
        assertTrue(prefs.startWithSound)
        assertFalse(prefs.autoAdvance)
        sheet.findViewById<MaterialSwitch>(R.id.menu_sound)!!.performClick()
        sheet.findViewById<MaterialSwitch>(R.id.menu_advance)!!.performClick()
        assertFalse(prefs.startWithSound)
        assertTrue(prefs.autoAdvance)

        assertEquals(0, prefs.breakMinutes)
        sheet.findViewById<View>(R.id.menu_break)!!.performClick()
        assertEquals(15, prefs.breakMinutes)
        assertEquals(
            activity.getString(R.string.break_every, 15),
            sheet.findViewById<TextView>(R.id.menu_break_value)!!.text.toString(),
        )

        // Clear view is on unless switched off.
        assertTrue(prefs.clearView)
        sheet.findViewById<MaterialSwitch>(R.id.menu_clear)!!.performClick()
        assertFalse(prefs.clearView)

        assertTrue(prefs.skipSponsored)
        sheet.findViewById<MaterialSwitch>(R.id.menu_skip_ads)!!.performClick()
        assertFalse(prefs.skipSponsored)

        // Keep-awake follows its switch immediately.
        val awake = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        assertTrue(activity.window.attributes.flags and awake != 0)
        sheet.findViewById<MaterialSwitch>(R.id.menu_awake)!!.performClick()
        assertTrue(activity.window.attributes.flags and awake == 0)

        // Log in goes to Facebook's own login page.
        sheet.findViewById<View>(R.id.menu_account)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(sheet.isShowing)
        assertEquals(Links.LOGIN_URL, shadowOf(activity.web()).lastLoadedUrl)
    }

    @Test
    fun pageScriptCarriesTheSettings() {
        val prefs = Prefs(app)
        prefs.startWithSound = false
        prefs.autoAdvance = true
        fun script(p: Prefs) = PageScript.build(app, p)
        val script = script(prefs)
        prefs.clearView = false
        assertTrue(script(prefs).contains("""var cfg = {"sound":false,"advance":true,"casting":false,"clean":false,"skipAds":true,"seek":true};"""))
        prefs.clearView = true
        assertTrue(script(prefs).contains("""var cfg = {"sound":false,"advance":true,"casting":false,"clean":true,"skipAds":true,"seek":true};"""))
        assertFalse(script.contains("/*CONFIG*/"))
        assertEquals(
            """window.__spool&&window.__spool.set({"sound":false,"advance":true,"casting":true,"clean":true,"skipAds":true,"seek":true})""",
            PageScript.update(prefs, casting = true),
        )
    }

    @Test
    fun breakTimerFiresAfterWatchingNotWaiting() {
        var now = 0L
        val due = mutableListOf<Int>()
        val timer = BreakTimer(clock = { now }) { due += it }
        val looper = shadowOf(Looper.getMainLooper())
        fun advance(ms: Long) {
            now += ms
            looper.idleFor(java.time.Duration.ofMillis(ms))
        }
        timer.configure(15)
        timer.start()
        advance(10 * 60_000L)
        timer.stop()
        advance(2 * 60_000L) // away briefly: not counted, not forgotten
        timer.start()
        advance(4 * 60_000L)
        assertTrue(due.isEmpty())
        advance(61_000L)
        assertEquals(listOf(15), due)

        timer.stop()
        advance(BreakTimer.FORGET_AFTER_MS + 1000) // a long absence starts a new session
        timer.start()
        advance(14 * 60_000L)
        assertEquals(listOf(15), due)
        advance(61_000L)
        assertEquals(listOf(15, 15), due)
    }

    private fun report(url: String, ok: Boolean, ids: String = "[]", videos: String = "[]") =
        """{"t":"page","url":"$url","ok":$ok,"ms":1200,"ids":$ids,"list":$videos,"title":"Reels","text":10,"nodes":50}"""

    @Test
    fun blankSignedInPageIsReplacedByAReelFoundOnIt() {
        val activity = launch()
        val web = activity.web()
        val panel = activity.findViewById<View>(R.id.status_panel)
        activity.bridgeReady = true // Robolectric's WebView has no message bridge of its own

        activity.findViewById<View>(R.id.handle).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        (ShadowDialog.getLatestDialog() as BottomSheetDialog).findViewById<View>(R.id.menu_reels)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Links.REELS_URL, shadowOf(web).lastLoadedUrl)
        assertEquals(View.VISIBLE, panel.visibility)
        assertEquals(
            activity.getString(R.string.finding_title),
            activity.findViewById<TextView>(R.id.status_title).text.toString(),
        )

        // What the phone showed: the page loads but holds nothing, though it names a reel.
        activity.onPageMessage(report(Links.REELS_URL, ok = false, ids = """["1880168286656615"]"""))
        assertEquals("https://m.facebook.com/reel/1880168286656615/", shadowOf(web).lastLoadedUrl)
        assertEquals(View.VISIBLE, panel.visibility)

        activity.onPageMessage(report("https://m.facebook.com/reel/1880168286656615/", ok = true))
        assertEquals(View.GONE, panel.visibility)
        val prefs = Prefs(app)
        assertEquals(Links.REELS_URL, prefs.entry(loggedIn = false))
        assertTrue(prefs.entryViaId(loggedIn = false))
    }

    @Test
    fun whenNoAddressShowsReelsThePanelSaysSo() {
        val activity = launch()
        activity.bridgeReady = true
        activity.findViewById<View>(R.id.handle).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        (ShadowDialog.getLatestDialog() as BottomSheetDialog).findViewById<View>(R.id.menu_reels)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val tried = mutableListOf<String>()
        repeat(EntryFinder.ENTRY_POINTS.size) {
            val url = shadowOf(activity.web()).lastLoadedUrl
            tried += url
            activity.onPageMessage(report(url, ok = false))
        }
        assertEquals(EntryFinder.ENTRY_POINTS, tried)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.status_panel).visibility)
        assertEquals(
            activity.getString(R.string.no_reels_title),
            activity.findViewById<TextView>(R.id.status_title).text.toString(),
        )
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.status_buttons).visibility)

        // "Try again" starts the search over.
        activity.findViewById<View>(R.id.status_retry).performClick()
        assertEquals(Links.REELS_URL, shadowOf(activity.web()).lastLoadedUrl)
        assertEquals(
            activity.getString(R.string.finding_title),
            activity.findViewById<TextView>(R.id.status_title).text.toString(),
        )
    }

    @Test
    fun aLogInPageDuringTheSearchIsLeftOnScreen() {
        val activity = launch()
        activity.bridgeReady = true
        activity.findViewById<View>(R.id.handle).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        (ShadowDialog.getLatestDialog() as BottomSheetDialog).findViewById<View>(R.id.menu_reels)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        activity.onPageMessage(report("https://m.facebook.com/login.php?next=x", ok = false))
        assertEquals(View.GONE, activity.findViewById<View>(R.id.status_panel).visibility)
        assertEquals(Links.REELS_URL, shadowOf(activity.web()).lastLoadedUrl)
    }

    @Test
    fun aVideoElementWithoutPictureStillCountsAsAReelPage() {
        val activity = launch()
        activity.bridgeReady = true
        activity.findViewById<View>(R.id.handle).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        (ShadowDialog.getLatestDialog() as BottomSheetDialog).findViewById<View>(R.id.menu_reels)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        activity.onPageMessage(report(Links.REELS_URL, ok = false, videos = """[{"on":true,"w":0,"h":0}]"""))
        assertEquals(View.GONE, activity.findViewById<View>(R.id.status_panel).visibility)
        assertEquals(Links.REELS_URL, shadowOf(activity.web()).lastLoadedUrl)
    }

    @Test
    fun diagnosticsReportHasTheFactsAndNoAddressValues() {
        val activity = launch()
        activity.bridgeReady = true
        Diagnostics.clear()
        activity.onPageMessage(
            report("https://m.facebook.com/reel/?wtsid=SECRETVALUE", ok = false, videos = """[{"on":false,"w":0,"h":0,"src":"none"}]"""),
        )
        val text = activity.buildReport(page = null)
        assertTrue(text.contains("Spool ${BuildConfig.VERSION_NAME}"))
        assertTrue(text.contains("Signed in: false"))
        assertTrue(text.contains("page reel=false"))
        assertTrue(text.contains("https://m.facebook.com/reel/?wtsid"))
        assertTrue(text.contains("video off-screen 0x0"))
        assertFalse(text.contains("SECRETVALUE"))
    }

    @Test
    fun reelsAreNotSentAnywhereUnlessCasting() {
        val activity = launch()
        Diagnostics.clear()
        activity.onPageMessage("""{"t":"reel","src":"https://video.xx.fbcdn.net/v.mp4","title":"x","pos":1.5}""")
        assertFalse(Diagnostics.dump().contains("cast"))
    }

    @Test
    fun pageMessagesReachClipboardAndShareSheet() {
        val activity = launch()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val link = "https://www.facebook.com/reel/29534704626187303/?mibextid=k7lLrc"

        activity.onPageMessage("""{"t":"copy","text":"$link"}""")
        assertEquals(link, clipboard.primaryClip!!.getItemAt(0).text.toString())

        activity.onPageMessage("""{"t":"share","title":"A reel","text":"Look","url":"$link"}""")
        val chooser = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("Look\n$link", send.getStringExtra(Intent.EXTRA_TEXT))

        // Junk from the page is ignored.
        activity.onPageMessage("not json")
        activity.onPageMessage("""{"t":"launch","text":"x"}""")
        activity.onPageMessage("""{"t":"share","text":"","url":""}""")
        activity.onPageMessage(null)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `the save button shows by default and the menu switch hides it`() {
        val activity = launch()
        val save = activity.findViewById<View>(R.id.save)
        assertEquals(View.VISIBLE, save.visibility)

        activity.findViewById<View>(R.id.handle).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val sheet = ShadowDialog.getLatestDialog() as BottomSheetDialog
        sheet.findViewById<MaterialSwitch>(R.id.menu_save)!!.isChecked = false
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(Prefs(app).saveButton)
        assertEquals(View.GONE, save.visibility)
        Prefs(app).saveButton = true
    }

    @Test
    fun `only a video file on Facebook's CDN is taken for saving`() {
        val activity = launch()
        fun toastAfter(answer: String?): String {
            activity.onReelToSave(answer)
            shadowOf(Looper.getMainLooper()).idle()
            return org.robolectric.shadows.ShadowToast.getTextOfLatestToast()
        }
        val none = activity.getString(R.string.no_reel_to_save)
        assertEquals(none, toastAfter(null))
        assertEquals(none, toastAfter("""{"file":"","id":""}"""))
        assertEquals(none, toastAfter("""{"file":"https://evil.example/reel.mp4","id":"1234567890"}"""))
        assertEquals(none, toastAfter("""{"file":"http://video.xx.fbcdn.net/v/reel.mp4","id":"1234567890"}"""))
        assertEquals(none, toastAfter("""{"file":"https://fbcdn.net.evil.example/reel.mp4","id":"1234567890"}"""))
        assertEquals(none, toastAfter("""{"file":"blob:https://m.facebook.com/abc","id":"1234567890"}"""))
        assertTrue(shadowOf(app.contentResolver).insertStatements.isEmpty())
    }

    @Test
    fun `the Messenger button hands the reel's link to Messenger`() {
        val activity = launch()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.send).visibility)
        activity.onReelToSend("""{"file":"","id":"2309565732957288"}""")
        val sent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_SEND, sent.action)
        assertEquals("com.facebook.orca", sent.`package`)
        assertEquals("text/plain", sent.type)
        assertEquals("https://www.facebook.com/reel/2309565732957288/", sent.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun `without Messenger the link goes to the phone's share sheet`() {
        val activity = launch()
        // A phone with no Messenger: sending to that package finds nothing. Android's own
        // share sheet is always there.
        shadowOf(app).checkActivities(true)
        shadowOf(app.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_CHOOSER),
            android.content.pm.ResolveInfo().apply {
                activityInfo = android.content.pm.ActivityInfo().apply { packageName = "android"; name = "Chooser" }
            },
        )
        try {
            activity.onReelToSend("""{"file":"","id":"2309565732957288"}""")
            val chooser = shadowOf(activity).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION")
            val inner = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals(null, inner.`package`)
            assertEquals("https://www.facebook.com/reel/2309565732957288/", inner.getStringExtra(Intent.EXTRA_TEXT))
        } finally {
            shadowOf(app).checkActivities(false)
        }
    }

    @Test
    fun `a reel with no id is not sent anywhere`() {
        val activity = launch()
        for (answer in listOf(null, "not json", """{"file":"https://video.xx.fbcdn.net/a.mp4","id":""}""", """{"id":"12/../3"}""")) {
            activity.onReelToSend(answer)
            assertEquals(null, shadowOf(activity).nextStartedActivity)
            assertEquals(activity.getString(R.string.no_reel_to_send), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        }
    }

    @Test
    fun `the seek bar appears when the page reports a reel's time and goes when it has none`() {
        val activity = launch()
        val strip = activity.findViewById<SeekStrip>(R.id.seek)
        val frame = activity.findViewById<SeekLayout>(R.id.root)
        assertEquals(View.GONE, strip.visibility)
        assertFalse(frame.seekEnabled)

        activity.onPageMessage("""{"t":"time","pos":5,"dur":20,"playing":false,"rate":1}""")
        assertEquals(View.VISIBLE, strip.visibility)
        assertTrue(frame.seekEnabled)
        assertEquals(0.25f, strip.fraction(), 0.001f)

        activity.onPageMessage("""{"t":"time","dur":0}""")
        assertEquals(View.GONE, strip.visibility)
        assertFalse(frame.seekEnabled)

        // Switched off in the menu, it stays away whatever the page says.
        Prefs(app).seekBar = false
        try {
            val quiet = launch()
            quiet.onPageMessage("""{"t":"time","pos":5,"dur":20,"playing":true,"rate":1}""")
            assertEquals(View.GONE, quiet.findViewById<View>(R.id.seek).visibility)
            assertFalse(quiet.findViewById<SeekLayout>(R.id.root).seekEnabled)
        } finally {
            Prefs(app).seekBar = true
        }
    }

    /** Signed in, on some other page, so that a swap to Reels shows as a new load. */
    private fun signedInElsewhere(): Pair<MainActivity, WebView> {
        android.webkit.CookieManager.getInstance().setCookie(Links.REELS_URL, "c_user=1234567")
        val activity = launch()
        val web = activity.web()
        web.loadUrl("https://m.facebook.com/settings/")
        return activity to web
    }

    @Test
    fun `arriving at the home feed as a page, signed in, is swapped for Reels`() {
        val (_, web) = signedInElsewhere()
        val client = shadowOf(web).webViewClient
        client.onPageStarted(web, "https://m.facebook.com/", null)
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/", false)
        client.onPageFinished(web, "https://m.facebook.com/")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Links.REELS_URL, shadowOf(web).lastLoadedUrl)
    }

    @Test
    fun `the Comment button moving a reel's address to the home address in place is left alone`() {
        val (_, web) = signedInElsewhere()
        val client = shadowOf(web).webViewClient
        // The reels page, loaded as a page.
        client.onPageStarted(web, "https://m.facebook.com/reel/", null)
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/reel/", false)
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/reel/?referral_source=x", false)
        client.onPageFinished(web, "https://m.facebook.com/reel/?referral_source=x")
        // As in the phone's log: no new page, just the address changing, then "finished".
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/", false)
        client.onPageFinished(web, "https://m.facebook.com/")
        client.onPageFinished(web, "https://m.facebook.com/")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("https://m.facebook.com/settings/", shadowOf(web).lastLoadedUrl)
        // Back to the reel, and out to the home address again: still left alone.
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/reel/?referral_source=x", false)
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/", false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("https://m.facebook.com/settings/", shadowOf(web).lastLoadedUrl)
    }

    @Test
    fun `an in-place move to the home feed from anywhere but reels is still swapped`() {
        val (_, web) = signedInElsewhere()
        val client = shadowOf(web).webViewClient
        client.onPageStarted(web, "https://m.facebook.com/login/", null)
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/login/", false)
        client.onPageFinished(web, "https://m.facebook.com/login/")
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/", false) // signed in without a reload
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Links.REELS_URL, shadowOf(web).lastLoadedUrl)
    }

    @Test
    fun `a Comment tap while the reels page is still loading is left alone too`() {
        val (_, web) = signedInElsewhere()
        val client = shadowOf(web).webViewClient
        client.onPageStarted(web, "https://m.facebook.com/reel/", null)
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/reel/", false)
        // No "finished" yet for the reels page.
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/", false)
        client.onPageFinished(web, "https://m.facebook.com/")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("https://m.facebook.com/settings/", shadowOf(web).lastLoadedUrl)
    }

    @Test
    fun `a load of reels that Facebook answers with the home feed is still swapped`() {
        val (_, web) = signedInElsewhere()
        val client = shadowOf(web).webViewClient
        client.onPageStarted(web, "https://m.facebook.com/reel/", null)
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/reel/", false)
        client.onPageFinished(web, "https://m.facebook.com/reel/")
        // A new page, started as reels and redirected to the home feed.
        client.onPageStarted(web, "https://m.facebook.com/reel/", null)
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/", false)
        client.onPageFinished(web, "https://m.facebook.com/")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Links.REELS_URL, shadowOf(web).lastLoadedUrl)
    }

    @Test
    fun `leaving the reel's comments by loading the home feed is swapped again`() {
        val (_, web) = signedInElsewhere()
        val client = shadowOf(web).webViewClient
        client.onPageStarted(web, "https://m.facebook.com/reel/", null)
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/reel/", false)
        client.onPageFinished(web, "https://m.facebook.com/reel/")
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/", false) // Comment, in place
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("https://m.facebook.com/settings/", shadowOf(web).lastLoadedUrl)
        client.onPageStarted(web, "https://m.facebook.com/", null) // a real load of the home feed
        client.doUpdateVisitedHistory(web, "https://m.facebook.com/", true)
        client.onPageFinished(web, "https://m.facebook.com/")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Links.REELS_URL, shadowOf(web).lastLoadedUrl)
    }
}
