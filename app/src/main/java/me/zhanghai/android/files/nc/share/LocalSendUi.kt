/*
 * nc fork: navigation drawer item and shared preferences for LocalSend LAN transfer.
 */

package me.zhanghai.android.files.nc.share

import android.content.Context
import android.os.Build
import androidx.annotation.DrawableRes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.navigation.NavigationItem

internal object LocalSendUi {
    private const val PREFS_NAME = "nc_localsend"
    private const val KEY_ALIAS = "alias"

    fun getDeviceAlias(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_ALIAS, null)?.trim()
        if (!saved.isNullOrEmpty()) {
            return saved
        }
        return Build.MODEL?.trim()?.takeIf { it.isNotEmpty() } ?: "NC"
    }

    fun setDeviceAlias(context: Context, alias: String) {
        val trimmed = alias.trim()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (trimmed.isEmpty()) {
            prefs.edit().remove(KEY_ALIAS).apply()
        } else {
            prefs.edit().putString(KEY_ALIAS, trimmed).apply()
        }
    }
}

/** Drawer entry opening the LocalSend v2 LAN receiver screen. */
class ReceiveNavigationItem : NavigationItem() {
    override val id: Long = R.string.nc_lan_receive_title.toLong()

    @DrawableRes
    override val iconRes: Int = R.drawable.nc_lan_share_icon_white_24dp

    override fun getTitle(context: Context): String =
        context.getString(R.string.nc_lan_receive_title)

    override fun onClick(listener: Listener) {
        listener.launchIntent(LocalSendReceiveActivity.createIntent(listener.currentPath))
        listener.closeNavigationDrawer()
    }
}
