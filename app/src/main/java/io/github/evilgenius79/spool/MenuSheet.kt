package io.github.evilgenius79.spool

import android.app.Activity
import android.os.Build
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch

/** The bottom sheet behind the floating button: navigation, settings and account. */
class MenuSheet(
    private val activity: Activity,
    private val prefs: Prefs,
    private val loggedIn: Boolean,
    private val castDevice: String?,
    private val onAction: (Action) -> Unit,
    private val onSettingsChanged: () -> Unit,
) {
    enum class Action { REELS, RELOAD, BROWSER, CAST, DIAGNOSTICS, LOG_IN, LOG_OUT, ABOUT }

    fun show(): BottomSheetDialog {
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(R.layout.sheet_menu)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED

        fun <T : View> find(id: Int): T = checkNotNull(dialog.findViewById(id))
        fun action(id: Int, action: Action) = find<View>(id).setOnClickListener {
            dialog.dismiss()
            onAction(action)
        }

        find<TextView>(R.id.menu_status).setText(
            if (loggedIn) R.string.status_signed_in else R.string.status_signed_out,
        )
        action(R.id.menu_reels, Action.REELS)
        action(R.id.menu_reload, Action.RELOAD)
        action(R.id.menu_browser, Action.BROWSER)
        action(R.id.menu_about, Action.ABOUT)
        action(R.id.menu_diagnostics, Action.DIAGNOSTICS)
        action(R.id.menu_cast, Action.CAST)
        find<TextView>(R.id.menu_cast_value).text = castDevice ?: activity.getString(R.string.cast_off)
        find<TextView>(R.id.menu_account).apply {
            setText(if (loggedIn) R.string.menu_log_out else R.string.menu_log_in)
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (loggedIn) R.drawable.ic_logout else R.drawable.ic_person, 0, 0, 0,
            )
        }
        action(R.id.menu_account, if (loggedIn) Action.LOG_OUT else Action.LOG_IN)

        fun toggle(id: Int, value: Boolean, save: (Boolean) -> Unit) =
            find<MaterialSwitch>(id).apply {
                isChecked = value
                setOnCheckedChangeListener { _, checked ->
                    save(checked)
                    onSettingsChanged()
                }
            }
        toggle(R.id.menu_sound, prefs.startWithSound) { prefs.startWithSound = it }
        toggle(R.id.menu_advance, prefs.autoAdvance) { prefs.autoAdvance = it }
        toggle(R.id.menu_awake, prefs.keepAwake) { prefs.keepAwake = it }
        toggle(R.id.menu_clear, prefs.clearView) { prefs.clearView = it }
        toggle(R.id.menu_skip_ads, prefs.skipSponsored) { prefs.skipSponsored = it }
        toggle(R.id.menu_send, prefs.messengerButton) { prefs.messengerButton = it }
        toggle(R.id.menu_seek, prefs.seekBar) { prefs.seekBar = it }
        // Saving needs Android 10; on older phones the switch would do nothing.
        toggle(R.id.menu_save, prefs.saveButton) { prefs.saveButton = it }.isVisible =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        val breakValue = find<TextView>(R.id.menu_break_value)
        fun showBreak() {
            val minutes = prefs.breakMinutes
            breakValue.text = if (minutes == 0) {
                activity.getString(R.string.break_off)
            } else {
                activity.getString(R.string.break_every, minutes)
            }
        }
        showBreak()
        find<View>(R.id.menu_break).setOnClickListener {
            val choices = Prefs.BREAK_CHOICES
            prefs.breakMinutes = choices[(choices.indexOf(prefs.breakMinutes) + 1) % choices.size]
            showBreak()
            onSettingsChanged()
        }

        dialog.show()
        return dialog
    }
}
