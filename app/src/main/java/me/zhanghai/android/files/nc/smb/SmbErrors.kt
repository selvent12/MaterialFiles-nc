/*
 * nc fork: plain messages for the usual SMB errors.
 */

package me.zhanghai.android.files.nc.smb

import android.content.Context
import com.hierynomus.mssmb2.SMBApiException
import me.zhanghai.android.files.R
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Upstream shows the raw exception, e.g. "AccessDeniedException: /: STATUS_LOGON_FAILURE
 * (0xc000006d): Authentication failed for 'user' using ...NtlmAuthenticator@4a1b2c3".
 * This gives a plain sentence instead, with the status code kept at the end.
 */
object SmbErrors {
    /**
     * @param inFileList the message is shown in the file list (it then says how to fix the server)
     * @return null if [throwable] is not one of the errors known here
     */
    fun describe(context: Context, throwable: Throwable, inFileList: Boolean): String? {
        val chain = generateSequence(throwable) { it.cause }.take(16).toList()
        val apiException = chain.firstNotNullOfOrNull { it as? SMBApiException }
        if (apiException != null) {
            val status = apiException.status?.name
            val messageRes = when (status) {
                "STATUS_LOGON_FAILURE", "STATUS_WRONG_PASSWORD" ->
                    if (inFileList) {
                        R.string.nc_smb_error_logon_in_file_list
                    } else {
                        R.string.nc_smb_error_logon
                    }
                "STATUS_ACCOUNT_DISABLED", "STATUS_ACCOUNT_LOCKED_OUT",
                "STATUS_ACCOUNT_RESTRICTION", "STATUS_ACCOUNT_EXPIRED",
                "STATUS_PASSWORD_EXPIRED", "STATUS_PASSWORD_MUST_CHANGE",
                "STATUS_LOGON_TYPE_NOT_GRANTED" -> R.string.nc_smb_error_account
                "STATUS_ACCESS_DENIED" -> R.string.nc_smb_error_access_denied
                "STATUS_BAD_NETWORK_NAME" -> R.string.nc_smb_error_bad_share
                else -> return null
            }
            return "${context.getString(messageRes)} ($status)"
        }
        return when {
            chain.any {
                it is SmbNotLocalException
                    || it is me.zhanghai.android.files.nc.net.NotLocalNetworkException
            } ->
                context.getString(R.string.nc_smb_error_not_local)
            chain.any { it is UnknownHostException } ->
                context.getString(R.string.nc_smb_error_unknown_host)
            chain.any {
                it is ConnectException || it is NoRouteToHostException
                    || it is SocketTimeoutException
            } -> context.getString(R.string.nc_smb_error_unreachable)
            else -> null
        }
    }
}
