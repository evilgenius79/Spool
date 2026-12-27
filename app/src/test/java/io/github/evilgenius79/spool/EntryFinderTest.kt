package io.github.evilgenius79.spool

import io.github.evilgenius79.spool.EntryFinder.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryFinderTest {

    private val reels = "https://m.facebook.com/reel/"
    private val tab = "https://m.facebook.com/reel/?s=tab"
    private val watch = "https://m.facebook.com/watch/"
    private val home = "https://m.facebook.com/"
    private val none = emptyList<String>()

    @Test
    fun firstAddressThatShowsAReelWins() {
        val finder = EntryFinder()
        assertEquals(Step.Load(reels, 1, lookForIds = false), finder.start())
        assertEquals(Step.Found(reels, viaId = false), finder.onPage("$reels?referral_source=unknown", true, none))
        assertFalse(finder.isActive)
        // Later reports (the person browsing) are none of the finder's business.
        assertNull(finder.onPage(home, false, none))
    }

    @Test
    fun blankPagesMoveDownTheList() {
        val finder = EntryFinder()
        finder.start()
        assertEquals(Step.Load(tab, 2, false), finder.onPage(reels, false, none))
        assertEquals(Step.Load(watch, 3, false), finder.onPage(tab, false, none))
        assertEquals(Step.Found(watch, viaId = false), finder.onPage("https://m.facebook.com/watch/?ref=x", true, none))
    }

    @Test
    fun aReelIdFromAnyPageOpensTheViewerOnce() {
        val finder = EntryFinder()
        finder.start()
        // The blank page still mentions a reel: start the viewer from it.
        assertEquals(
            Step.Load("https://m.facebook.com/reel/1880168286656615/", 2, false),
            finder.onPage(reels, false, listOf("not-an-id", "1880168286656615", "29534704626187303")),
        )
        assertEquals(
            Step.Found(reels, viaId = true),
            finder.onPage("https://m.facebook.com/reel/1880168286656615/", true, none),
        )
    }

    @Test
    fun aFailedIdIsNotRetriedAndTheListContinues() {
        val finder = EntryFinder()
        finder.start()
        finder.onPage(reels, false, listOf("1880168286656615"))
        assertEquals(Step.Load(tab, 3, false), finder.onPage("https://m.facebook.com/reel/1880168286656615/", false, listOf("222222222222")))
        assertEquals(Step.Load(watch, 4, false), finder.onPage(tab, false, listOf("333333333333")))
    }

    @Test
    fun theHomeFeedIsOnlyMinedForIdsAndThenItGivesUp() {
        val finder = EntryFinder()
        finder.start()
        finder.onPage(reels, false, none)
        finder.onPage(tab, false, none)
        assertEquals(Step.Load(home, 4, lookForIds = true), finder.onPage(watch, false, none))
        // A video playing in the feed is not the reel viewer: its id is used instead.
        val again = EntryFinder()
        again.start()
        listOf(reels, tab).forEach { again.onPage(it, false, none) }
        again.onPage(watch, false, none)
        assertEquals(
            Step.Load("https://m.facebook.com/reel/777777777777/", 5, false),
            again.onPage(home, true, listOf("777777777777")),
        )
        // The quick look finds nothing yet; the full report then does.
        assertNull(finder.onIds(none))
        assertEquals(Step.Load("https://m.facebook.com/reel/777777777777/", 5, false), finder.onIds(listOf("777777777777")))
        assertEquals(Step.Found(home, viaId = true), finder.onPage("https://m.facebook.com/reel/777777777777/", true, none))

        val second = EntryFinder()
        second.start()
        listOf(reels, tab, watch).forEach { second.onPage(it, false, none) }
        assertEquals(Step.GiveUp, second.onPage(home, false, none))
        assertFalse(second.isActive)
    }

    @Test
    fun facebookSendingUsElsewhereStopsTheSearch() {
        val finder = EntryFinder()
        finder.start()
        assertEquals(
            Step.ShowPage,
            finder.onPage("https://m.facebook.com/login.php?next=https%3A%2F%2Fm.facebook.com%2Freel%2F", false, listOf("1880168286656615")),
        )
        assertFalse(finder.isActive)

        val checkpoint = EntryFinder()
        checkpoint.start()
        assertEquals(Step.ShowPage, checkpoint.onPage("https://m.facebook.com/checkpoint/1501092823525282/", false, none))
    }

    @Test
    fun theRememberedAddressGoesFirst() {
        val finder = EntryFinder()
        assertEquals(Step.Load(watch, 1, false), finder.start(remembered = watch))
        assertEquals(Step.Load(reels, 2, false), finder.onPage(watch, false, none))
        assertEquals(Step.Load(tab, 3, false), finder.onPage(reels, false, none))
        assertEquals(Step.Load(home, 4, lookForIds = true), finder.onPage(tab, false, none))

        // An address that only ever worked through an id is read for ids straight away.
        val viaId = EntryFinder()
        assertEquals(Step.Load(reels, 1, lookForIds = true), viaId.start(remembered = reels, rememberedViaId = true))
        assertEquals(Step.Load("https://m.facebook.com/reel/555555555555/", 2, false), viaId.onIds(listOf("555555555555")))
        assertTrue(viaId.isActive)

        // Something no longer on the list is ignored.
        assertEquals(Step.Load(reels, 1, false), EntryFinder().start(remembered = "https://m.facebook.com/gone/"))
    }

    @Test
    fun cancelledSearchesIgnoreReports() {
        val finder = EntryFinder()
        finder.start()
        finder.cancel()
        assertNull(finder.onPage(reels, true, none))
        assertNull(finder.onIds(listOf("1880168286656615")))
    }
}
