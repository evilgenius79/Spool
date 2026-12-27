package io.github.evilgenius79.spool

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.mediarouter.app.MediaRouteDialogFactory
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueData
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import java.util.concurrent.Executors

/**
 * Casting to a Chromecast or Google TV through the Google Cast SDK.
 *
 * Android's WebView leaves out the web's own casting API, so the app does it natively:
 * the page script reports the video file the reel on screen is playing, and that URL is
 * loaded on the TV. The phone keeps playing, silently, as the remote: swipe there and
 * the TV follows.
 *
 * Nothing here runs until the person taps "Cast to TV", so a phone without Google Play
 * services (or with a broken one) is unaffected by its presence.
 */
class CastController(
    private val activity: AppCompatActivity,
    private val onChanged: () -> Unit,
) {
    private var castContext: CastContext? = null
    private var starting = false

    private fun session(): CastSession? = try {
        castContext?.sessionManager?.currentCastSession
    } catch (e: RuntimeException) {
        null
    }

    val isCasting: Boolean get() = session()?.isConnected == true

    val deviceName: String? get() = session()?.takeIf { it.isConnected }?.castDevice?.friendlyName

    private val listener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) = onChanged()
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = onChanged()
        override fun onSessionEnded(session: CastSession, error: Int) = onChanged()
        override fun onSessionSuspended(session: CastSession, reason: Int) = onChanged()
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            Diagnostics.log("cast: session failed to start, error $error")
            onChanged()
        }
        override fun onSessionResumeFailed(session: CastSession, error: Int) = onChanged()
        override fun onSessionStarting(session: CastSession) = Unit
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
    }

    /** The menu row: pick a TV, or show the controls for the one in use. */
    fun open() {
        val services = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity)
        if (services != ConnectionResult.SUCCESS) {
            Diagnostics.log("cast: Google Play services unavailable, code $services")
            toast(R.string.cast_needs_play_services)
            return
        }
        val ready = castContext
        if (ready != null) {
            showDialog(ready)
            return
        }
        if (starting) return
        starting = true
        try {
            CastContext.getSharedInstance(activity.applicationContext, Executors.newSingleThreadExecutor())
                .addOnSuccessListener { context ->
                    starting = false
                    castContext = context
                    context.sessionManager.addSessionManagerListener(listener, CastSession::class.java)
                    Diagnostics.log("cast: ready")
                    if (!activity.isFinishing && !activity.isDestroyed) showDialog(context)
                }
                .addOnFailureListener { error ->
                    starting = false
                    Diagnostics.log("cast: could not start, $error")
                    toast(R.string.cast_failed)
                }
        } catch (e: RuntimeException) {
            starting = false
            Diagnostics.log("cast: could not start, $e")
            toast(R.string.cast_failed)
        }
    }

    private fun showDialog(context: CastContext) {
        val fragments = activity.supportFragmentManager
        if (fragments.isStateSaved) return
        try {
            val factory = MediaRouteDialogFactory.getDefault()
            if (isCasting) {
                factory.onCreateControllerDialogFragment().show(fragments, "spool-cast-controller")
                return
            }
            val selector = context.mergedSelector
            if (selector == null) {
                toast(R.string.cast_failed)
                return
            }
            factory.onCreateChooserDialogFragment()
                .apply { routeSelector = selector }
                .show(fragments, "spool-cast-chooser")
        } catch (e: RuntimeException) {
            Diagnostics.log("cast: could not show the device list, $e")
            toast(R.string.cast_failed)
        }
    }

    /**
     * Plays a reel's video file on the TV, on repeat like the phone does, starting from
     * where the phone is.
     */
    fun play(url: String, title: String, positionSeconds: Double) {
        val client = session()?.remoteMediaClient ?: return
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, title)
        }
        val media = MediaInfo.Builder(url)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType("video/mp4")
            .setMetadata(metadata)
            .build()
        val queue = MediaQueueData.Builder()
            .setItems(listOf(MediaQueueItem.Builder(media).setAutoplay(true).build()))
            .setRepeatMode(MediaStatus.REPEAT_MODE_REPEAT_SINGLE)
            .build()
        val request = MediaLoadRequestData.Builder()
            .setQueueData(queue)
            .setAutoplay(true)
            .setCurrentTime((positionSeconds * 1000).toLong().coerceAtLeast(0))
            .build()
        try {
            client.load(request).setResultCallback { result ->
                if (!result.status.isSuccess) {
                    Diagnostics.log("cast: the TV refused the reel, status ${result.status.statusCode}")
                }
            }
        } catch (e: RuntimeException) {
            Diagnostics.log("cast: could not send the reel, $e")
        }
    }

    fun release() {
        try {
            castContext?.sessionManager?.removeSessionManagerListener(listener, CastSession::class.java)
        } catch (e: RuntimeException) {
            // Already gone.
        }
    }

    private fun toast(message: Int) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
}
