package io.github.evilgenius79.spool

import android.content.Context

/** Builds the JavaScript that is injected into Facebook pages (assets/spool.js). */
object PageScript {

    private const val CONFIG_SLOT =
        """/*CONFIG*/{"sound":true,"advance":false,"casting":false,"clean":true,"skipAds":true,"seek":true}/*END*/"""

    @Volatile
    private var template: String? = null

    private fun template(context: Context): String =
        template ?: context.assets.open("spool.js").bufferedReader().use { it.readText() }
            .also {
                check(CONFIG_SLOT in it) { "spool.js has no config slot" }
                template = it
            }

    fun config(prefs: Prefs, casting: Boolean): String =
        """{"sound":${prefs.startWithSound},"advance":${prefs.autoAdvance},"casting":$casting,""" +
            """"clean":${prefs.clearView},"skipAds":${prefs.skipSponsored},"seek":${prefs.seekBar}}"""

    /** The whole script with the current settings baked in. */
    fun build(context: Context, prefs: Prefs, casting: Boolean = false): String =
        template(context)
            .replace(CONFIG_SLOT, config(prefs, casting))

    /** Pushes changed settings into a page that already runs the script. */
    fun update(prefs: Prefs, casting: Boolean = false): String =
        "window.__spool&&window.__spool.set(" +
            config(prefs, casting) + ")"

    /** Evaluates to a JSON string describing the page, or "null" where the script is absent. */
    const val DESCRIBE = "JSON.stringify(window.__spool?window.__spool.describe():null)"

    /**
     * Evaluates to a JSON string for a page whose address changed in place: its usual
     * description, how many places to type it has, and whether it speaks of comments.
     * Counts and yes/no only; nothing the page says is carried over.
     */
    const val AFTER_STAY = "JSON.stringify({page:window.__spool?window.__spool.describe():null," +
        "inputs:document.querySelectorAll('textarea,input:not([type=hidden]),[contenteditable=\"true\"]').length," +
        "comment:/comment/i.test(((document.body&&document.body.innerText)||'').slice(0,20000))})"

    /** Evaluates to a JSON array string of reel or video ids the page mentions. */
    const val IDS = "JSON.stringify(window.__spool?window.__spool.ids():[])"

    /** Evaluates to a JSON string naming the video file and id of the reel on screen. */
    const val CURRENT = "JSON.stringify(window.__spool?window.__spool.current():null)"

    /** Moves the reel on screen to a point between its start (0) and its end (1). */
    fun seek(fraction: Float): String =
        "window.__spool&&window.__spool.seek(" +
            String.format(java.util.Locale.US, "%.4f", fraction.coerceIn(0f, 1f)) + ")"

    /** Pause playback when the app leaves the screen, and pick it up again afterwards. */
    const val BACKGROUND = "window.__spool&&window.__spool.background()"
    const val FOREGROUND = "window.__spool&&window.__spool.foreground()"
}
