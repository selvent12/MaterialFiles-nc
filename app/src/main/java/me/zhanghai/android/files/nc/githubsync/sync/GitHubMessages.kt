/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.sync

import android.content.Context
import android.text.format.DateUtils
import me.zhanghai.android.files.R
import me.zhanghai.android.files.nc.githubsync.engine.GitHubException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

object GitHubMessages {
    fun describe(context: Context, error: Throwable): String =
        when (error) {
            is GitHubException -> describe(context, error)
            is UnknownHostException, is ConnectException, is SocketTimeoutException,
            is NoRouteToHostException -> context.getString(R.string.nc_github_error_network)
            else -> error.localizedMessage ?: error.javaClass.simpleName
        }

    private fun describe(context: Context, error: GitHubException): String =
        when (error) {
            is GitHubException.InvalidUrl -> context.getString(R.string.nc_github_error_url)
            is GitHubException.MissingToken ->
                context.getString(R.string.nc_github_error_missing_token)
            is GitHubException.BadCredentials ->
                context.getString(R.string.nc_github_error_bad_credentials)
            is GitHubException.Forbidden ->
                if (error.ssoRequired) context.getString(R.string.nc_github_error_sso)
                else context.getString(
                    R.string.nc_github_error_forbidden_format, error.detail.orEmpty()
                )
            is GitHubException.NotFound -> context.getString(R.string.nc_github_error_not_found)
            is GitHubException.RateLimited -> context.getString(
                R.string.nc_github_error_rate_limit_format,
                DateUtils.formatDateTime(
                    context, error.resetAtEpochSeconds * 1000,
                    DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or
                        DateUtils.FORMAT_ABBREV_MONTH
                )
            )
            is GitHubException.Http ->
                context.getString(R.string.nc_github_error_http_format, error.statusCode)
            is GitHubException.NoReleases ->
                context.getString(R.string.nc_github_error_no_releases)
            is GitHubException.InvalidRegex ->
                context.getString(R.string.nc_github_error_regex_format, error.pattern)
            is GitHubException.UnsafeFileName ->
                context.getString(R.string.nc_github_error_file_name)
            is GitHubException.IntegrityCheckFailed ->
                context.getString(R.string.nc_github_error_integrity)
            is GitHubException.HostNotAllowed ->
                context.getString(R.string.nc_github_error_host_format, error.host)
        }
}
