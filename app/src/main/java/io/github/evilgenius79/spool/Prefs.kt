package io.github.evilgenius79.spool

import android.content.Context
import androidx.core.content.edit

/** The handful of settings the app keeps, in SharedPreferences. */
class Prefs(context: Context) {

    private val store = context.getSharedPreferences("spool", Context.MODE_PRIVATE)

    /** Unmute reels as they start instead of waiting for "Tap to unmute". */
    var startWithSound: Boolean
        get() = store.getBoolean("sound", true)
        set(value) = store.edit { putBoolean("sound", value) }

    /** Move to the next reel when the current one finishes. */
    var autoAdvance: Boolean
        get() = store.getBoolean("advance", false)
        set(value) = store.edit { putBoolean("advance", value) }

    /** Hide Facebook's text and buttons so only the video shows. */
    var clearView: Boolean
        get() = store.getBoolean("clear", true)
        set(value) = store.edit { putBoolean("clear", value) }

    /** Blank reels labelled "Sponsored" and scroll past them. */
    var skipSponsored: Boolean
        get() = store.getBoolean("skipAds", true)
        set(value) = store.edit { putBoolean("skipAds", value) }

    var keepAwake: Boolean
        get() = store.getBoolean("awake", true)
        set(value) = store.edit { putBoolean("awake", value) }

    /** Minutes of watching before a reminder; 0 turns it off. */
    var breakMinutes: Int
        get() = store.getInt("break", 0)
        set(value) = store.edit { putInt("break", value) }

    var seenIntro: Boolean
        get() = store.getBoolean("intro", false)
        set(value) = store.edit { putBoolean("intro", value) }

    /** Show the floating button that saves the reel on screen (Android 10 and newer). */
    var saveButton: Boolean
        get() = store.getBoolean("saveButton", true)
        set(value) = store.edit { putBoolean("saveButton", value) }

    /** Show the line along the bottom that scrubs through the reel. */
    var seekBar: Boolean
        get() = store.getBoolean("seekBar", true)
        set(value) = store.edit { putBoolean("seekBar", value) }

    /** Show the floating button that sends the reel on screen to a Messenger chat. */
    var messengerButton: Boolean
        get() = store.getBoolean("messengerButton", true)
        set(value) = store.edit { putBoolean("messengerButton", value) }

    private inner class Spot(private val key: String, private val startY: Float) : MenuHandle.Position {
        override var onRight: Boolean
            get() = store.getBoolean(key + "Right", false)
            set(value) = store.edit { putBoolean(key + "Right", value) }
        override var y: Float
            get() = store.getFloat(key + "Y", startY)
            set(value) = store.edit { putFloat(key + "Y", value) }
    }

    /** Where the menu button rests. */
    val menuSpot: MenuHandle.Position = Spot("handle", 0.36f)

    /** Where the save button rests: at first just below the menu button. */
    val saveSpot: MenuHandle.Position = Spot("save", 0.46f)

    /** Where the Messenger button rests: at first below the save button. */
    val sendSpot: MenuHandle.Position = Spot("send", 0.56f)

    /**
     * The Facebook address that last showed reels, kept separately for signed-in and
     * signed-out use because the two get different sites. See [EntryFinder].
     */
    fun entry(loggedIn: Boolean): String? = store.getString(entryKey(loggedIn), null)

    /** Whether that address only works as a source of reel ids. */
    fun entryViaId(loggedIn: Boolean): Boolean = store.getBoolean(entryKey(loggedIn) + "ViaId", false)

    fun rememberEntry(loggedIn: Boolean, url: String, viaId: Boolean) = store.edit {
        putString(entryKey(loggedIn), url)
        putBoolean(entryKey(loggedIn) + "ViaId", viaId)
    }

    fun forgetEntry(loggedIn: Boolean) = store.edit {
        remove(entryKey(loggedIn))
        remove(entryKey(loggedIn) + "ViaId")
    }

    private fun entryKey(loggedIn: Boolean) = if (loggedIn) "entryIn" else "entryOut"

    companion object {
        val BREAK_CHOICES = intArrayOf(0, 15, 30, 60)
    }
}
