/*
 * nc fork: the app's own language setting on Android 13+.
 */

package me.zhanghai.android.files.nc.settings

import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import androidx.core.os.LocaleListCompat
import me.zhanghai.android.files.app.application

object NcLocales {
    /**
     * Sets the app's language (empty: follow the system). Android keeps it and recreates the
     * app's screens in that language.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun setApplicationLocales(locales: LocaleListCompat) {
        application.getSystemService<LocaleManager>()?.applicationLocales =
            LocaleList.forLanguageTags(locales.toLanguageTags())
    }
}
