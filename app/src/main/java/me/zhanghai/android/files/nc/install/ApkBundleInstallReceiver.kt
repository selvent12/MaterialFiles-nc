/*
 * nc fork: install apps split into several APK files.
 */

package me.zhanghai.android.files.nc.install

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.backgroundActivityStartNotificationTemplate
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe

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
            PendingInstallConfirmation.clear(sessionId, context)
        }
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                } ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (PendingInstallConfirmation.putIfBackground(sessionId, confirm)) {
                    context.startActivitySafe(confirm)
                } else {
                    notifyConfirmation(
                        confirm,
                        context.getString(R.string.nc_install_bundle_confirm_title_format, fileName),
                        context.getString(R.string.nc_install_bundle_confirm_text),
                        context
                    )
                }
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

    @SuppressLint("MissingPermission")
    private fun notifyConfirmation(
        intent: Intent,
        title: CharSequence,
        text: CharSequence?,
        context: Context
    ) {
        val pendingIntent = PendingIntent.getActivity(
            context, intent.hashCode(), intent, PendingIntent.FLAG_ONE_SHOT or
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = backgroundActivityStartNotificationTemplate.createBuilder(context)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pendingIntent)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(intent.hashCode(), notification)
        } catch (e: SecurityException) {
            e.printStackTrace()
        }
    }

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
