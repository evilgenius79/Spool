package io.github.evilgenius79.spool

import java.net.URLDecoder

/**
 * Every decision about a URL lives here: what loads inside the app, what is handed to
 * another app, and what is dropped. Pure Kotlin so it can be unit-tested on the JVM.
 *
 * Parsing is deliberately strict. A host is only trusted when it is plain
 * letters/digits/dots/hyphens with no user-info, backslashes or whitespace, so tricks
 * like `https://facebook.com@evil.example/` never count as Facebook.
 */
object Links {

    const val REELS_URL = "https://m.facebook.com/reel/"
    const val LOGIN_URL =
        "https://m.facebook.com/login.php?next=https%3A%2F%2Fm.facebook.com%2Freel%2F"

    sealed interface Route {
        /** Let the WebView carry on with this navigation. */
        data object Allow : Route

        /** Drop the navigation; the current page stays. */
        data object Block : Route

        /** Load this (rewritten) URL in the WebView instead. */
        data class Load(val url: String) : Route

        /**
         * Hand the URL to another app (browser, SMS, mail ...). With [browserOnly] it must
         * go to a web browser, never to an app that claims the link (the Facebook app, or
         * this one).
         */
        data class External(val url: String, val browserOnly: Boolean = false) : Route
    }

    data class Parsed(val scheme: String, val host: String, val path: String)

    /** Domains whose pages may load inside the app (the domain itself and any subdomain). */
    private val internalDomains = listOf(
        "facebook.com", "fb.com", "fb.watch", "fb.me", "fbsbx.com", "meta.com", "messenger.com",
    )

    /** Facebook's outbound-link redirector: always a link to somewhere else. */
    private val shimHosts = setOf("l.facebook.com", "lm.facebook.com")

    /** Non-web schemes the site's share sheet may use, which other apps handle. */
    private val handoffSchemes = setOf("sms", "smsto", "mailto", "tel", "whatsapp")

    /** Subframes may use these freely; everything else in a subframe is dropped. */
    private val frameSchemes = setOf("http", "https", "about", "blob", "data")

    /** The page behind every "Open app" button; it redirects to an `intent://` URL. */
    private const val OPEN_APP_PATH = "/mobile/android/fblox_open_app"

    private val urlPattern = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://([^/?#]*)([^?#]*)")
    private val hostPattern = Regex("^[a-z0-9]([a-z0-9.-]*[a-z0-9])?$")
    private val portPattern = Regex("^[0-9]{1,5}$")
    private val appReelPattern = Regex("^fb://fullscreen_video/([0-9]{5,25})(?:[/?#].*)?$")
    private val fallbackPattern = Regex("[#;]S\\.browser_fallback_url=([^;]+)")
    private val linkInTextPattern = Regex("https?://[^\\s<>\"']+")
    private val loggedInPattern = Regex("(^|;\\s*)c_user=[0-9]+")
    private val shimTargetPattern = Regex("[?&]u=([^&#]+)")
    private val reelsPathPattern = Regex("^/(reels?|watch)(/|$)")
    private val chromeMajorPattern = Regex(" Chrome/([0-9]+)\\.")

    fun parse(url: String): Parsed? {
        if (url.any { it <= ' ' || it == '\\' }) return null
        val match = urlPattern.find(url) ?: return null
        val authority = match.groupValues[2]
        if ('@' in authority) return null
        val host = authority.substringBefore(':').lowercase()
        if (':' in authority && !portPattern.matches(authority.substringAfter(':'))) return null
        if (!hostPattern.matches(host)) return null
        return Parsed(match.groupValues[1].lowercase(), host, match.groupValues[3])
    }

    fun isInternalHost(host: String): Boolean =
        internalDomains.any { host == it || host.endsWith(".$it") }

    /** A page of Facebook's that may be shown in the app, as opposed to a redirector. */
    private fun isViewable(p: Parsed): Boolean =
        p.scheme == "https" && isInternalHost(p.host) && p.host !in shimHosts &&
            !p.path.startsWith(OPEN_APP_PATH)

    /**
     * @param mainFrame whether the navigation replaces the whole page
     * @param userInitiated whether a tap (or a redirect that followed one) caused it;
     *   other apps are only ever opened for those
     */
    fun route(url: String, mainFrame: Boolean = true, userInitiated: Boolean = true): Route {
        val scheme = url.substringBefore(':', "").lowercase()
        if (!mainFrame) return if (scheme in frameSchemes) Route.Allow else Route.Block
        return when (scheme) {
            "https", "http" -> routeWeb(url, scheme, userInitiated)
            "about" -> Route.Allow
            // The mobile site links some videos straight into the Facebook app.
            "fb" -> appReelPattern.find(url)
                ?.let { Route.Load("$REELS_URL${it.groupValues[1]}/") } ?: Route.Block
            // "Open in app" links. Do what a browser does when the app is not installed:
            // follow the web fallback if there is one, otherwise stay put.
            "intent" -> fallbackOf(url)?.let { Route.Load(it) } ?: Route.Block
            in handoffSchemes -> if (userInitiated) Route.External(url) else Route.Block
            else -> Route.Block
        }
    }

    private fun routeWeb(url: String, scheme: String, userInitiated: Boolean): Route {
        val p = parse(url) ?: return Route.Block
        if (p.host in shimHosts) {
            // Go straight to where the link points instead of through the redirector,
            // which the Facebook app (if installed) would otherwise claim.
            val target = shimTarget(url)
            return when {
                target != null -> {
                    val inner = route(target, mainFrame = true, userInitiated = userInitiated)
                    if (inner == Route.Allow) Route.Load(target) else inner
                }
                userInitiated -> Route.External(url, browserOnly = true)
                else -> Route.Block
            }
        }
        if (!isInternalHost(p.host)) {
            return if (userInitiated) Route.External(url) else Route.Block
        }
        if (p.path.startsWith(OPEN_APP_PATH)) return Route.Block
        return if (scheme == "http") Route.Load("https" + url.substring(4)) else Route.Allow
    }

    /** Where an `l.facebook.com/l.php?u=...` redirector link leads, if that is a web page. */
    fun shimTarget(shimUrl: String): String? {
        val encoded = shimTargetPattern.find(shimUrl)?.groupValues?.get(1) ?: return null
        val target = try {
            URLDecoder.decode(encoded, "UTF-8")
        } catch (e: IllegalArgumentException) {
            return null
        }
        val p = parse(target) ?: return null
        return target.takeIf { (p.scheme == "https" || p.scheme == "http") && p.host !in shimHosts }
    }

    /** The `browser_fallback_url` of an `intent://` link, if it is a Facebook page. */
    fun fallbackOf(intentUrl: String): String? {
        val encoded = fallbackPattern.find(intentUrl)?.groupValues?.get(1) ?: return null
        val url = try {
            URLDecoder.decode(encoded, "UTF-8")
        } catch (e: IllegalArgumentException) {
            return null
        }
        return url.takeIf { parse(it)?.let(::isViewable) == true }
    }

    /**
     * The first Facebook link in text that another app shared or asked us to open, as
     * https. Anything that is not a Facebook page is ignored.
     */
    fun fromIncoming(text: String?): String? {
        if (text == null) return null
        for (match in linkInTextPattern.findAll(text)) {
            val raw = match.value.trimEnd('.', ',', ')', ';', '!', '?')
            val url = if (raw.startsWith("http://")) "https://" + raw.substring(7) else raw
            if (parse(url)?.let(::isViewable) == true) return url
        }
        return null
    }

    /** Facebook's home feed, which this app swaps for Reels once signed in. */
    fun isHomeFeed(url: String?): Boolean {
        val p = parse(url ?: return false) ?: return false
        return p.host in setOf("facebook.com", "www.facebook.com", "m.facebook.com") &&
            p.path in setOf("", "/", "/home.php")
    }

    /** A page of Facebook's that plays reels full screen: `/reel`, `/reels` or `/watch`. */
    fun isReelsPage(url: String?): Boolean {
        val p = parse(url ?: return false) ?: return false
        return p.host in setOf("facebook.com", "www.facebook.com", "m.facebook.com") &&
            reelsPathPattern.containsMatchIn(p.path)
    }

    /**
     * Whether a reel's video address can be handed to a TV: a plain https file on
     * Facebook's CDN. A `blob:` address (video assembled in the page) cannot be.
     */
    fun isCastable(videoUrl: String?): Boolean {
        val p = parse(videoUrl ?: return false) ?: return false
        return p.scheme == "https" && (p.host == "fbcdn.net" || p.host.endsWith(".fbcdn.net"))
    }

    /**
     * The public address of a reel, from the id Facebook's page gives it. Checked
     * 29 December 2026: `https://www.facebook.com/reel/<id>/` opens that reel, and is
     * what the reel's own page names as its address. Null for anything but a plain number.
     */
    fun reelLink(id: String?): String? {
        if (id == null || id.length !in 5..24 || !id.all { it in '0'..'9' }) return null
        return "https://www.facebook.com/reel/$id/"
    }

    /**
     * An address as it may appear in the diagnostics report: scheme, host and path, the
     * names of its query parameters but none of their values, and no fragment.
     */
    fun redact(url: String?): String {
        if (url.isNullOrEmpty()) return "-"
        val scheme = url.substringBefore(':', "").lowercase()
        if (scheme != "https" && scheme != "http") {
            return url.substringBefore('?').substringBefore('#').take(60)
        }
        val p = parse(url) ?: return "$scheme:(unreadable)"
        val names = url.substringAfter('?', "").substringBefore('#').split('&')
            .map { it.substringBefore('=') }.filter { it.isNotEmpty() }.take(10)
        return buildString {
            append(p.scheme).append("://").append(p.host).append(p.path.take(120))
            if (names.isNotEmpty()) append('?').append(names.joinToString("&"))
            if ('#' in url) append('#')
        }
    }

    /** `c_user` is the cookie Facebook sets for a signed-in account. */
    fun isLoggedIn(cookieHeader: String?): Boolean =
        cookieHeader != null && loggedInPattern.containsMatchIn(cookieHeader)

    /**
     * The user agent Chrome on Android sends: the "reduced" form, with a fixed
     * `Android 10; K` in place of the real Android version and device name, and only the
     * major browser version. Built from the WebView's own agent so the version is true.
     *
     * This matters beyond hiding the `; wv` marker. Facebook picks a site by device name:
     * tested 26 December 2026, the name `SM-A176U1` (Galaxy A17 5G), whether in this
     * string or in the model client hint, makes m.facebook.com redirect to the desktop
     * site signed out and return empty pages signed in. `K` gets the mobile site.
     */
    fun browserUserAgent(webViewUserAgent: String): String {
        val major = chromeMajorPattern.find(webViewUserAgent)?.groupValues?.get(1)
            // Not a Chromium WebView agent: just drop the embedded-view markers.
            ?: return webViewUserAgent.replace("; wv)", ")").replace(Regex(" Version/[0-9]+(\\.[0-9]+)*"), "")
        val mobile = if (" Mobile " in webViewUserAgent) "Mobile " else ""
        return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/$major.0.0.0 ${mobile}Safari/537.36"
    }
}
