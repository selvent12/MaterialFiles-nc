/*
 * nc fork: Android's install confirmation, kept until NC is on screen again.
 */

package me.zhanghai.android.files.nc.install

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import me.zhanghai.android.files.util.startActivitySafe

/**
 * When the installer asks for confirmation while NC is in the background, upstream only posts a
 * notification ("tap to confirm"). Android TV does not show notifications, so the confirmation
 * would be lost. It is kept here and shown when an app activity is resumed again.
 */
object PendingInstallConfirmation {
    private var resumedCount = 0
    private val pending = LinkedHashMap<Int, Intent>()

    val isInForeground: Boolean
        @Synchronized
        get() = resumedCount > 0

    fun onActivityResumed(activity: Activity) {
        synchronized(this) {
            ++resumedCount
        }
        showIfPending(activity)
    }

    @Synchronized
    fun onActivityPaused() {
        if (resumedCount > 0) {
            --resumedCount
        }
    }

    @Synchronized
    fun put(sessionId: Int, intent: Intent) {
        pending[sessionId] = intent
    }

    /**
     * Atomically evaluates foreground state: returns true if an activity is currently resumed,
     * otherwise queues [intent] for [sessionId] and returns false.
     */
    @Synchronized
    fun putIfBackground(sessionId: Int, intent: Intent): Boolean {
        if (resumedCount > 0) {
            return true
        }
        pending[sessionId] = intent
        return false
    }

    /** The session ended (installed, failed or cancelled): nothing left to confirm. */
    fun clear(sessionId: Int, context: Context? = null) {
        val removed = synchronized(this) { pending.remove(sessionId) }
        if (removed != null && context != null) {
            NotificationManagerCompat.from(context).cancel(removed.hashCode())
        }
    }

    /** Shows the next confirmation kept for later, if any, instead of its notification. */
    fun showIfPending(activity: Activity) {
        val intent = synchronized(this) {
            val iterator = pending.entries.iterator()
            if (!iterator.hasNext()) {
                return
            }
            val next = iterator.next().value
            iterator.remove()
            next
        }
        // Same id as the confirmation notification for this intent.
        NotificationManagerCompat.from(activity).cancel(intent.hashCode())
        activity.startActivitySafe(intent)
    }
}
