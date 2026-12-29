package io.github.evilgenius79.spool

import io.github.evilgenius79.spool.Links.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinksTest {

    @Test
    fun facebookPagesLoadInTheApp() {
        listOf(
            "https://m.facebook.com/reel/",
            "https://m.facebook.com/reel/?referral_source=unknown",
            "https://www.facebook.com/reel/1880168286656615/?mibextid=k7lLrc",
            "https://m.facebook.com/login.php?next=https%3A%2F%2Fm.facebook.com%2Freel%2F",
            "https://m.facebook.com/unified/login_via/app/?next=x&bn=Y29t",
            "https://m.facebook.com/story.php?story_fbid=1&id=2&__cft__[0]=AZX",
            "https://fb.watch/abc123/",
            "https://accountscenter.meta.com/",
        ).forEach { assertEquals(it, Route.Allow, Links.route(it)) }
    }

    @Test
    fun plainHttpIsUpgraded() {
        assertEquals(
            Route.Load("https://m.facebook.com/reel/1/"),
            Links.route("http://m.facebook.com/reel/1/"),
        )
    }

    @Test
    fun otherSitesGoToAnotherAppOnlyAfterATap() {
        val url = "https://example.com/article?id=1"
        assertEquals(Route.External(url), Links.route(url, userInitiated = true))
        assertEquals(Route.Block, Links.route(url, userInitiated = false))
        assertEquals(Route.External("https://www.instagram.com/reel/abc/"), Links.route("https://www.instagram.com/reel/abc/"))
    }

    @Test
    fun outboundRedirectorIsUnwrapped() {
        // Facebook wraps outside links as l.facebook.com/l.php?u=<target>.
        assertEquals(
            Route.External("https://example.com/a?b=1&c=2"),
            Links.route("https://l.facebook.com/l.php?u=https%3A%2F%2Fexample.com%2Fa%3Fb%3D1%26c%3D2&h=AT0xyz"),
        )
        assertEquals(
            Route.Block,
            Links.route("https://l.facebook.com/l.php?u=https%3A%2F%2Fexample.com%2F", userInitiated = false),
        )
        // A wrapped Facebook page just loads.
        assertEquals(
            Route.Load("https://m.facebook.com/reel/1/"),
            Links.route("https://lm.facebook.com/l.php?u=https%3A%2F%2Fm.facebook.com%2Freel%2F1%2F"),
        )
        // Nothing usable inside: open the redirector itself, in a browser only.
        val bare = "https://l.facebook.com/l.php?h=AT0"
        assertEquals(Route.External(bare, browserOnly = true), Links.route(bare))
        val nonWeb = "https://l.facebook.com/l.php?u=intent%3A%2F%2Fx%23Intent%3Bend"
        assertEquals(Route.External(nonWeb, browserOnly = true), Links.route(nonWeb))
        val loop = "https://l.facebook.com/l.php?u=https%3A%2F%2Fl.facebook.com%2Fl.php"
        assertEquals(Route.External(loop, browserOnly = true), Links.route(loop))
    }

    @Test
    fun lookalikeHostsAreNotFacebook() {
        listOf(
            "https://facebook.com.evil.example/reel/",
            "https://notfacebook.com/reel/",
            "https://evilfb.watch/x",
            "https://m-facebook.com/",
        ).forEach { assertEquals(it, Route.External(it), Links.route(it)) }
        // Malformed authorities are refused outright rather than guessed at.
        listOf(
            "https://facebook.com@evil.example/reel/",
            "https://evil.example\\@m.facebook.com/reel/",
            "https://m.facebook.com:abc/reel/",
            "https:///reel/",
            "https://m.facebook.com /reel/",
        ).forEach { assertEquals(it, Route.Block, Links.route(it)) }
    }

    @Test
    fun openAppPromptsStayInTheApp() {
        // Captured from the "Open app" button on m.facebook.com/reel/, December 2026.
        assertEquals(
            Route.Block,
            Links.route(
                "https://m.facebook.com/mobile/android/fblox_open_app/?surface=reels" +
                    "&upsell_id=lox_secondary_header_upsell&url=https%3A%2F%2Fm.facebook.com%2Freel%2F",
            ),
        )
        assertEquals(
            Route.Block,
            Links.route("intent://www_link?url=https%3A%2F%2Fm.facebook.com%2Freel%2F&wtsid=loup_0rk"),
        )
        assertEquals(Route.Block, Links.route("market://details?id=com.facebook.katana"))
        assertEquals(Route.Block, Links.route("fb://profile/4"))
        assertEquals(Route.Block, Links.route("javascript:alert(1)"))
        assertEquals(Route.Block, Links.route("file:///data/data/x"))
    }

    @Test
    fun intentLinksFollowTheirFacebookFallback() {
        val fallback = "https://m.facebook.com/login.php?next=https%3A%2F%2Fm.facebook.com%2Freel%2F"
        val encoded = java.net.URLEncoder.encode(fallback, "UTF-8")
        assertEquals(
            Route.Load(fallback),
            Links.route("intent://login#Intent;scheme=fb;package=com.facebook.katana;S.browser_fallback_url=$encoded;end"),
        )
        // A fallback that leaves Facebook, or loops back to the open-app page, is not followed.
        assertEquals(
            Route.Block,
            Links.route("intent://x#Intent;scheme=fb;S.browser_fallback_url=https%3A%2F%2Fevil.example%2F;end"),
        )
        assertEquals(
            Route.Block,
            Links.route("intent://x#Intent;S.browser_fallback_url=https%3A%2F%2Fm.facebook.com%2Fmobile%2Fandroid%2Ffblox_open_app%2F;end"),
        )
        assertEquals(Route.Block, Links.route("intent://x#Intent;S.browser_fallback_url=%ZZ;end"))
    }

    @Test
    fun inAppVideoLinksBecomeReelPages() {
        assertEquals(
            Route.Load("https://m.facebook.com/reel/1880168286656615/"),
            Links.route("fb://fullscreen_video/1880168286656615"),
        )
        assertEquals(
            Route.Load("https://m.facebook.com/reel/1880168286656615/"),
            Links.route("fb://fullscreen_video/1880168286656615?source=feed"),
        )
        assertEquals(Route.Block, Links.route("fb://fullscreen_video/../../x"))
    }

    @Test
    fun shareSheetSchemesNeedATap() {
        assertEquals(Route.External("sms:?body=hi"), Links.route("sms:?body=hi"))
        assertEquals(Route.External("whatsapp://send?text=hi"), Links.route("whatsapp://send?text=hi"))
        assertEquals(Route.Block, Links.route("sms:?body=hi", userInitiated = false))
    }

    @Test
    fun subframesCannotOpenOtherApps() {
        assertEquals(Route.Allow, Links.route("https://ads.example/frame", mainFrame = false))
        assertEquals(Route.Allow, Links.route("about:blank", mainFrame = false))
        assertEquals(Route.Block, Links.route("intent://x#Intent;end", mainFrame = false))
        assertEquals(Route.Block, Links.route("fb://fullscreen_video/12345678", mainFrame = false))
        assertEquals(Route.Block, Links.route("sms:123", mainFrame = false))
    }

    @Test
    fun sharedTextYieldsItsFacebookLink() {
        assertEquals(
            "https://www.facebook.com/reel/29534704626187303/?mibextid=k7lLrc",
            Links.fromIncoming("Look at this https://www.facebook.com/reel/29534704626187303/?mibextid=k7lLrc."),
        )
        assertEquals("https://fb.watch/abc/", Links.fromIncoming("http://fb.watch/abc/"))
        assertEquals(
            "https://m.facebook.com/share/r/1AbCdEf/",
            Links.fromIncoming("https://example.com/first then https://m.facebook.com/share/r/1AbCdEf/"),
        )
        assertNull(Links.fromIncoming("https://example.com/reel/1"))
        assertNull(Links.fromIncoming("https://facebook.com@evil.example/reel/1"))
        assertNull(Links.fromIncoming("https://l.facebook.com/l.php?u=https%3A%2F%2Fevil.example"))
        assertNull(Links.fromIncoming("javascript:alert(1)"))
        assertNull(Links.fromIncoming("no link here"))
        assertNull(Links.fromIncoming(null))
    }

    @Test
    fun homeFeedIsRecognised() {
        assertTrue(Links.isHomeFeed("https://m.facebook.com/"))
        assertTrue(Links.isHomeFeed("https://m.facebook.com/?wtsid=rdr_0"))
        assertTrue(Links.isHomeFeed("https://www.facebook.com/home.php"))
        assertFalse(Links.isHomeFeed("https://m.facebook.com/reel/"))
        assertFalse(Links.isHomeFeed("https://m.facebook.com/login.php"))
        assertFalse(Links.isHomeFeed("https://example.com/"))
        assertFalse(Links.isHomeFeed(null))
    }

    @Test
    fun reelsPagesAreRecognised() {
        assertTrue(Links.isReelsPage("https://m.facebook.com/reel/"))
        assertTrue(Links.isReelsPage("https://m.facebook.com/reel/1880168286656615/?mibextid=x"))
        assertTrue(Links.isReelsPage("https://m.facebook.com/reels/"))
        assertTrue(Links.isReelsPage("https://www.facebook.com/watch/?v=1880168286656615"))
        assertFalse(Links.isReelsPage("https://m.facebook.com/"))
        assertFalse(Links.isReelsPage("https://m.facebook.com/reelsomething/"))
        assertFalse(Links.isReelsPage("https://m.facebook.com/login.php?next=https%3A%2F%2Fm.facebook.com%2Freel%2F"))
        assertFalse(Links.isReelsPage("https://m.facebook.com/checkpoint/1501092823525282/"))
        assertFalse(Links.isReelsPage("https://example.com/reel/1"))
        assertFalse(Links.isReelsPage(null))
    }

    @Test
    fun onlyPlainCdnFilesCanBeCast() {
        assertTrue(Links.isCastable("https://video-iad6-1.xx.fbcdn.net/o1/v/t2/f2/m69/AQN.mp4?efg=abc&oh=00_x&oe=6950"))
        assertFalse(Links.isCastable("blob:https://m.facebook.com/7d0c1c5e-1"))
        assertFalse(Links.isCastable("http://video.xx.fbcdn.net/v.mp4"))
        assertFalse(Links.isCastable("https://fbcdn.net.evil.example/v.mp4"))
        assertFalse(Links.isCastable("https://example.com/v.mp4"))
        assertFalse(Links.isCastable(""))
        assertFalse(Links.isCastable(null))
    }

    @Test
    fun diagnosticsAddressesCarryNoValues() {
        assertEquals(
            "https://m.facebook.com/reel/1880168286656615/?mibextid&wtsid",
            Links.redact("https://m.facebook.com/reel/1880168286656615/?mibextid=k7lLrc&wtsid=rdr_0SECRET"),
        )
        assertEquals("https://m.facebook.com/reel/#", Links.redact("https://m.facebook.com/reel/#state=SECRET"))
        assertEquals(
            "https://m.facebook.com/login.php?next&refsrc",
            Links.redact("https://m.facebook.com/login.php?next=https%3A%2F%2Fm.facebook.com%2Freel%2F&refsrc=deprecated"),
        )
        assertEquals("intent://www_link", Links.redact("intent://www_link?url=https%3A%2F%2Fm.facebook.com&token=SECRET"))
        assertEquals("https:(unreadable)", Links.redact("https://user:SECRET@m.facebook.com/"))
        assertEquals("-", Links.redact(null))
        assertEquals("-", Links.redact(""))
    }

    @Test
    fun loginIsReadFromTheSessionCookie() {
        assertTrue(Links.isLoggedIn("datr=abc; sb=def; c_user=100001234567890; xs=1%3Aabc"))
        assertTrue(Links.isLoggedIn("c_user=100001234567890"))
        assertFalse(Links.isLoggedIn("datr=abc; sb=def; fr=0xyz"))
        assertFalse(Links.isLoggedIn("not_c_user=1"))
        assertFalse(Links.isLoggedIn(null))
    }

    @Test
    fun userAgentIsTheOneChromeSends() {
        // The WebView agent from the phone that got empty pages from Facebook.
        val chrome = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/159.0.0.0 Mobile Safari/537.36"
        assertEquals(
            chrome,
            Links.browserUserAgent(
                "Mozilla/5.0 (Linux; Android 17; SM-A176U1 Build/CP2A.260605.016; wv) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Version/4.0 Chrome/159.0.8154.107 Mobile Safari/537.36",
            ),
        )
        assertEquals(chrome, Links.browserUserAgent(chrome))
        // A tablet's agent has no "Mobile", and neither does Chrome's there.
        assertEquals(
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36",
            Links.browserUserAgent(
                "Mozilla/5.0 (Linux; Android 16; SM-X710 Build/BP2A; wv) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Version/4.0 Chrome/159.0.8154.107 Safari/537.36",
            ),
        )
        // Anything else only loses the embedded-view markers.
        assertEquals(
            "Mozilla/5.0 (Linux; Android 9) Gecko/20100101 Other/1.0",
            Links.browserUserAgent("Mozilla/5.0 (Linux; Android 9; wv) Gecko/20100101 Version/4.0 Other/1.0"),
        )
    }

    @Test
    fun `a reel's link is built from its id and nothing else`() {
        assertEquals("https://www.facebook.com/reel/2309565732957288/", Links.reelLink("2309565732957288"))
        for (bad in listOf(null, "", "123", "12345678901234567890123456789", "23095 65732", "2309565732957288/../x", "abc2309565732957288"))
            assertNull(bad.toString(), Links.reelLink(bad))
    }
}
