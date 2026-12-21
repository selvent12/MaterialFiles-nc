/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.data

import android.content.Context
import androidx.core.content.edit

/** Until when GitHub refuses requests, for each token (or none). */
interface RateLimitStorage {
    fun getRateLimitedUntil(scope: String): Long
    fun setRateLimitedUntil(scope: String, epochSeconds: Long)
}

class GitHubPreferences(context: Context) : RateLimitStorage {
    private val prefs = context.getSharedPreferences("nc_github", Context.MODE_PRIVATE)

    /** 0 to check only by hand. */
    var intervalHours: Int
        get() = prefs.getInt("interval_hours", 24)
        set(value) = prefs.edit { putInt("interval_hours", value) }

    var requiresUnmetered: Boolean
        get() = prefs.getBoolean("requires_unmetered", true)
        set(value) = prefs.edit { putBoolean("requires_unmetered", value) }

    var requiresCharging: Boolean
        get() = prefs.getBoolean("requires_charging", false)
        set(value) = prefs.edit { putBoolean("requires_charging", value) }

    var requiresBatteryNotLow: Boolean
        get() = prefs.getBoolean("requires_battery_not_low", true)
        set(value) = prefs.edit { putBoolean("requires_battery_not_low", value) }

    override fun getRateLimitedUntil(scope: String): Long =
        prefs.getLong("rate_limited_until:$scope", 0)

    override fun setRateLimitedUntil(scope: String, epochSeconds: Long) =
        prefs.edit { putLong("rate_limited_until:$scope", epochSeconds) }

    companion object {
        val INTERVALS_HOURS = listOf(0, 1, 6, 12, 24)
    }
}
