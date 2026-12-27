package io.github.evilgenius79.spool

/**
 * Works out which Facebook address actually shows reels for this account.
 *
 * `m.facebook.com/reel/` plays reels for a signed-out visitor, but Facebook does not
 * document any address for the signed-in mobile site, and a signed-in account can get a
 * blank page there. So the app tries a short list in turn and lets the page report
 * (spool.js) say whether a reel appeared. If none of the addresses shows one, it starts
 * the reel viewer from the id of any reel or video mentioned on those pages.
 *
 * Pure Kotlin: the activity feeds it page reports and carries out the steps it returns.
 */
class EntryFinder {

    sealed interface Step {
        /** Load [url]. With [lookForIds] the page is only wanted for the ids it mentions. */
        data class Load(val url: String, val attempt: Int, val lookForIds: Boolean) : Step

        /** Reels are playing. [entry] (and whether it needed an id) is worth remembering. */
        data class Found(val entry: String, val viaId: Boolean) : Step

        /** Facebook sent us somewhere else (log-in, a security check): show that page. */
        data object ShowPage : Step

        data object GiveUp : Step
    }

    var isActive = false
        private set

    private val pending = ArrayDeque<String>()
    private var entry = ""
    private var attempt = 0
    private var triedId = false
    private var loadingId = false

    /** @param remembered the entry that worked last time, tried first */
    fun start(remembered: String? = null, rememberedViaId: Boolean = false): Step.Load {
        pending.clear()
        pending.addAll(ENTRY_POINTS)
        if (remembered != null && pending.remove(remembered)) pending.addFirst(remembered)
        isActive = true
        attempt = 0
        triedId = false
        val first = checkNotNull(next())
        return if (rememberedViaId && first.url == remembered) first.copy(lookForIds = true) else first
    }

    /** The page report for the address being tried. */
    fun onPage(url: String, hasReel: Boolean, ids: List<String>): Step? {
        if (!isActive) return null
        // Videos on the home feed are not the reel viewer; that page is only read for ids.
        if (hasReel && !Links.isHomeFeed(url)) {
            isActive = false
            return Step.Found(entry, viaId = loadingId)
        }
        if (!Links.isReelsPage(url) && !Links.isHomeFeed(url)) {
            isActive = false
            return Step.ShowPage
        }
        return fromIds(ids) ?: next() ?: giveUp()
    }

    /** Ids read from a page that was loaded only to look for them. */
    fun onIds(ids: List<String>): Step? = if (isActive && !loadingId) fromIds(ids) else null

    fun cancel() {
        isActive = false
    }

    private fun next(): Step.Load? {
        entry = pending.removeFirstOrNull() ?: return null
        loadingId = false
        attempt++
        return Step.Load(entry, attempt, lookForIds = entry == HOME)
    }

    /** One attempt per search at opening the reel viewer on a specific reel. */
    private fun fromIds(ids: List<String>): Step.Load? {
        if (triedId) return null
        val id = ids.firstOrNull { idPattern.matches(it) } ?: return null
        triedId = true
        loadingId = true
        attempt++
        return Step.Load("${Links.REELS_URL}$id/", attempt, lookForIds = false)
    }

    private fun giveUp(): Step {
        isActive = false
        return Step.GiveUp
    }

    companion object {
        const val HOME = "https://m.facebook.com/"

        /** Tried in this order. The home feed is last and only mined for a reel id. */
        val ENTRY_POINTS = listOf(
            Links.REELS_URL,
            "https://m.facebook.com/reel/?s=tab",
            "https://m.facebook.com/watch/",
            HOME,
        )

        private val idPattern = Regex("[0-9]{6,25}")
    }
}
