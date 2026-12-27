package io.github.evilgenius79.spool

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject

/**
 * A short in-memory log of what the WebView and Facebook's page did, shown under
 * Menu > Diagnostics so a problem can be reported without a computer attached.
 *
 * Nothing is written to disk or sent anywhere. Addresses are logged without their query
 * values (see [Links.redact]); cookies, form contents and page text are never logged.
 */
object Diagnostics {

    private const val MAX_LINES = 250
    private const val MAX_CONSOLE = 40
    private const val MAX_NOTE = 160

    private val lines = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)
    private var consoleLines = 0

    @Synchronized
    fun log(event: String) {
        if (lines.size >= MAX_LINES) lines.removeFirst()
        lines.addLast("${clock.format(Date())} $event")
    }

    /** JavaScript errors from the page, capped so a noisy page cannot flush the log. */
    @Synchronized
    fun console(message: String, source: String?, line: Int) {
        if (consoleLines >= MAX_CONSOLE) return
        consoleLines++
        log("console ${message.take(160)} @${Links.redact(source)}:$line")
    }

    /**
     * A line from spool.js about what the reel list did (numbers and fixed words). Any
     * script on the page could post one, so it is cut short and kept to plain characters.
     */
    @Synchronized
    fun note(text: String) {
        val plain = text.take(MAX_NOTE).filter { it in ' '..'~' }
        if (plain.isNotBlank()) log("page: $plain")
    }

    @Synchronized
    fun dump(): String = lines.joinToString("\n")

    @Synchronized
    fun clear() {
        lines.clear()
        consoleLines = 0
    }

    /** One readable block for a page report from spool.js (`describe()`). */
    fun formatPage(page: JSONObject): String = buildString {
        append("url=").append(Links.redact(page.optString("url")))
        append("\n  title=\"").append(page.optString("title")).append('"')
        append(" ready=").append(page.optString("ready"))
        append(" text=").append(page.optInt("text"))
        append(" nodes=").append(page.optInt("nodes"))
        append(" videos=").append(page.optInt("videos"))
        append(" players=").append(page.optInt("players"))
        append(" parts=").append(page.optInt("parts"))
        append(" pager=").append(page.optBoolean("pager"))
        append(" dialog=").append(page.optBoolean("dialog"))
        append("\n  bg=").append(page.optString("bg"))
        append(" viewport=").append(page.optInt("vw")).append('x').append(page.optInt("vh"))
        append(" hidden=").append(page.optBoolean("hidden"))
        append(" size=").append(page.optInt("size"))
        append("\n  hints ").append(page.optString("hints"))
        append("\n  clear view ").append(page.optBoolean("clean"))
        append(" hid=").append(page.optInt("cleared"))
        append(" prompts hidden=").append(page.optInt("prompts"))
        append(" skip ads ").append(page.optBoolean("skipAds"))
        append(" ads found=").append(page.optInt("ads"))
        append(" removed=").append(page.optInt("adsGone"))
        val videos = page.optJSONArray("list") ?: return@buildString
        for (i in 0 until videos.length()) {
            val v = videos.optJSONObject(i) ?: continue
            append("\n  video ").append(if (v.optBoolean("on")) "on-screen" else "off-screen")
            append(' ').append(v.optInt("w")).append('x').append(v.optInt("h"))
            append(" ready=").append(v.optInt("rs")).append(" net=").append(v.optInt("ns"))
            append(" error=").append(v.optInt("err"))
            append(if (v.optBoolean("paused")) " paused" else " playing")
            append(if (v.optBoolean("muted")) " muted" else " sound")
            append(" at=").append(v.optInt("t")).append('/').append(v.optInt("d")).append('s')
            append(" src=").append(v.optString("src"))
            append(if (v.optBoolean("file")) " castable" else " not-castable")
            append(" box=").append(v.optJSONArray("box")?.join(",") ?: "")
        }
    }
}
