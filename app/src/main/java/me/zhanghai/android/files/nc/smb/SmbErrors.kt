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
import java.util.Locale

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
            val statusCode = apiException.statusCode and 0xffffffffL
            val messageRes = when (statusCode) {
                0xc000006dL, // STATUS_LOGON_FAILURE
                0xc000006aL -> // STATUS_WRONG_PASSWORD
                    if (inFileList) {
                        R.string.nc_smb_error_logon_in_file_list
                    } else {
                        R.string.nc_smb_error_logon
                    }
                0xc0000072L, // STATUS_ACCOUNT_DISABLED
                0xc0000234L, // STATUS_ACCOUNT_LOCKED_OUT
                0xc000006eL, // STATUS_ACCOUNT_RESTRICTION
                0xc0000193L, // STATUS_ACCOUNT_EXPIRED
                0xc0000071L, // STATUS_PASSWORD_EXPIRED
                0xc0000224L, // STATUS_PASSWORD_MUST_CHANGE
                0xc000015bL -> // STATUS_LOGON_TYPE_NOT_GRANTED
                    R.string.nc_smb_error_account
                0xc0000022L -> // STATUS_ACCESS_DENIED
                    R.string.nc_smb_error_access_denied
                0xc00000ccL -> // STATUS_BAD_NETWORK_NAME
                    R.string.nc_smb_error_bad_share
                else -> return null
            }
            val statusLabel = apiException.status
                ?.takeIf { it.name != "UNKNOWN" }
                ?.name
                ?: "0x%08x".format(Locale.ROOT, statusCode)
            return "${context.getString(messageRes)} ($statusLabel)"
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
