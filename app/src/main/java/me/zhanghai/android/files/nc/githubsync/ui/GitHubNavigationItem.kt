/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.ui

import android.content.Context
import androidx.annotation.DrawableRes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.navigation.NavigationItem
import me.zhanghai.android.files.util.createIntent

/** Drawer entry, next to "Receive over LAN". */
class GitHubNavigationItem : NavigationItem() {
    override val id: Long = R.string.nc_github_title.toLong()

    @DrawableRes
    override val iconRes: Int = R.drawable.nc_github_icon_white_24dp

    override fun getTitle(context: Context): String = context.getString(R.string.nc_github_title)

    override fun onClick(listener: Listener) {
        listener.launchIntent(GitHubReposActivity::class.createIntent())
        listener.closeNavigationDrawer()
    }
}
