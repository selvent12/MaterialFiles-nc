/*
 * nc fork: install apps split into several APK files.
 */

package me.zhanghai.android.files.nc.install

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.BackgroundActivityStarter
import me.zhanghai.android.files.util.showToast

/**
 * Result of a [PackageInstaller] session committed by [InstallApkBundleJob]: shows Android's own
 * confirmation screen when it asks for it, then says whether the app was installed.
 */
class ApkBundleInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: ""
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            PendingInstallConfirmation.clear(sessionId)
        }
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                } ?: return
                if (!isInForeground) {
                    PendingInstallConfirmation.put(sessionId, confirm)
                }
                BackgroundActivityStarter.startActivity(
                    confirm,
                    context.getString(R.string.nc_install_bundle_confirm_title_format, fileName),
                    context.getString(R.string.nc_install_bundle_confirm_text), context
                )
            }
            PackageInstaller.STATUS_SUCCESS ->
                context.showToast(
                    context.getString(R.string.nc_install_bundle_done_format, fileName),
                    Toast.LENGTH_LONG
                )
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                context.showToast(R.string.nc_install_bundle_cancelled)
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    ?: status.toString()
                context.showToast(
                    context.getString(R.string.nc_install_bundle_failed_format, fileName, message),
                    Toast.LENGTH_LONG
                )
            }
        }
    }

    private val isInForeground: Boolean
        get() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(
            Lifecycle.State.STARTED
        )

    companion object {
        private const val EXTRA_FILE_NAME = "me.zhanghai.android.files.nc.extra.FILE_NAME"

        fun createIntentSender(context: Context, sessionId: Int, fileName: String): IntentSender {
            val intent = Intent(context, ApkBundleInstallReceiver::class.java)
                .putExtra(EXTRA_FILE_NAME, fileName)
            // mutable: the installer adds the status extras to this intent
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            return PendingIntent.getBroadcast(context, sessionId, intent, flags).intentSender
        }
    }
}
