/*
 * nc fork: Android's install confirmation, kept until NC is on screen again.
 */

package me.zhanghai.android.files.nc.install

import android.app.Activity
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import me.zhanghai.android.files.util.startActivitySafe

/**
 * When the installer asks for confirmation while NC is in the background, upstream only posts a
 * notification ("tap to confirm"). Android TV does not show notifications, so the confirmation
 * would be lost. It is kept here and shown when the dual-pane screen comes back.
 */
object PendingInstallConfirmation {
    private var pending: Pending? = null

    private class Pending(val sessionId: Int, val intent: Intent)

    @Synchronized
    fun put(sessionId: Int, intent: Intent) {
        pending = Pending(sessionId, intent)
    }

    /** The session ended (installed, failed or cancelled): nothing left to confirm. */
    @Synchronized
    fun clear(sessionId: Int) {
        if (pending?.sessionId == sessionId) {
            pending = null
        }
    }

    /** Shows the confirmation kept for later, if any, instead of its notification. */
    fun showIfPending(activity: Activity) {
        val pending = synchronized(this) { pending.also { pending = null } } ?: return
        // Same id as BackgroundActivityStarter's notification for this intent.
        NotificationManagerCompat.from(activity).cancel(pending.intent.hashCode())
        activity.startActivitySafe(pending.intent)
    }
}
