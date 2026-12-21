/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.sync

import android.os.Build
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.nc.githubsync.data.AssetDownloader
import me.zhanghai.android.files.nc.githubsync.data.GitHubPreferences
import me.zhanghai.android.files.nc.githubsync.data.GitHubRepoStore
import me.zhanghai.android.files.nc.githubsync.data.KeystoreSecretStore
import me.zhanghai.android.files.nc.githubsync.data.PathTargetDirectory
import me.zhanghai.android.files.nc.githubsync.data.SecretStore
import me.zhanghai.android.files.nc.githubsync.data.UrlConnectionGitHubHttpClient
import me.zhanghai.android.files.nc.githubsync.engine.GitHubReleaseSource
import java.io.File

/** The module's objects. Nothing here connects to the internet by itself. */
object GitHubSync {
    val preferences: GitHubPreferences by lazy { GitHubPreferences(application) }

    val secrets: SecretStore by lazy { KeystoreSecretStore.create(application) }

    val store: GitHubRepoStore by lazy {
        GitHubRepoStore(File(application.filesDir, "nc_github/repositories.json"))
    }

    val source: GitHubReleaseSource by lazy {
        GitHubReleaseSource(
            UrlConnectionGitHubHttpClient("MaterialFiles-nc/${BuildConfig.VERSION_NAME}"),
            Build.SUPPORTED_ABIS.toList()
        )
    }

    val manager: GitHubSyncManager by lazy {
        GitHubSyncManager(
            store, secrets, preferences, source,
            AssetDownloader(source, File(application.cacheDir, "nc_github")),
            PathTargetDirectory::open, { GitHubMessages.describe(application, it) },
            { InstalledApps.readPackageName(application, it) }
        )
    }
}
