/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.nc.githubsync.data.AssetDownloader
import me.zhanghai.android.files.nc.githubsync.data.ConflictResolver
import me.zhanghai.android.files.nc.githubsync.data.GitHubRepoStore
import me.zhanghai.android.files.nc.githubsync.data.RateLimitStorage
import me.zhanghai.android.files.nc.githubsync.data.SecretStore
import me.zhanghai.android.files.nc.githubsync.data.TargetDirectory
import me.zhanghai.android.files.nc.githubsync.engine.GitHubAuthMode
import me.zhanghai.android.files.nc.githubsync.engine.GitHubException
import me.zhanghai.android.files.nc.githubsync.engine.GitHubReleaseSource
import me.zhanghai.android.files.nc.githubsync.engine.GitHubRepoConfig
import me.zhanghai.android.files.nc.githubsync.engine.GitHubSyncMode
import me.zhanghai.android.files.nc.githubsync.engine.ReleaseCandidate
import me.zhanghai.android.files.nc.githubsync.engine.ReleaseCheck
import me.zhanghai.android.files.nc.githubsync.engine.SyncResult
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

data class DownloadProgress(
    val status: Status,
    val fileName: String = "",
    val bytes: Long = 0,
    val total: Long? = null,
    val bytesPerSecond: Long = 0
) {
    enum class Status { CHECKING, DOWNLOADING, SAVING }

    val percent: Int?
        get() = total?.takeIf { it > 0 }?.let { (bytes * 100 / it).toInt().coerceIn(0, 100) }
}

enum class SyncAction {
    /** Checks, and downloads if the repository is set to [GitHubSyncMode.AUTO_DOWNLOAD]. */
    SYNC,

    /** Downloads the current release, even if it was already downloaded. */
    DOWNLOAD
}

/**
 * Upstream Obtainium parity: lib/providers/apps_provider.dart -> update check and download, for
 * files instead of installed apps.
 */
class GitHubSyncManager(
    private val store: GitHubRepoStore,
    private val secrets: SecretStore,
    private val rateLimits: RateLimitStorage,
    private val source: GitHubReleaseSource,
    private val downloader: AssetDownloader,
    private val openDirectory: (uri: String) -> TargetDirectory,
    private val describeError: (Exception) -> String,
    private val readPackageName: (File) -> String? = { null },
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    private class UserCancelledException : Exception()

    private val _progress = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())

    /** The repositories being worked on, by id. */
    val progress: StateFlow<Map<String, DownloadProgress>>
        get() = _progress

    private val cancelledIds: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap())
    private val repoMutexes = ConcurrentHashMap<String, Mutex>()

    /** One download at a time. */
    private val downloadMutex = Mutex()

    /** Stops the work on a repository and forgets what was downloaded of the file. */
    fun cancel(repoId: String) {
        if (repoId in _progress.value) {
            cancelledIds += repoId
        }
    }

    /**
     * @throws GitHubException.MissingToken rather than silently going on without the token that
     * was asked for
     */
    @Throws(GitHubException.MissingToken::class)
    fun getToken(config: GitHubRepoConfig): String? {
        val name = when (config.authMode) {
            GitHubAuthMode.NONE -> return null
            GitHubAuthMode.CUSTOM -> SecretStore.repoToken(config.id)
            GitHubAuthMode.GLOBAL -> SecretStore.GLOBAL_TOKEN
        }
        val token = secrets.get(name)
        if (token == null && (config.isPrivate || config.authMode == GitHubAuthMode.CUSTOM ||
                secrets.has(name))) {
            throw GitHubException.MissingToken()
        }
        return token
    }

    suspend fun sync(repoId: String, action: SyncAction): SyncResult =
        withContext(Dispatchers.IO) {
            repoMutexes.getOrPut(repoId) { Mutex() }.withLock { syncLocked(repoId, action) }
        }

    private suspend fun syncLocked(repoId: String, action: SyncAction): SyncResult {
        val config = store.get(repoId)?.config ?: return SyncResult.Cancelled
        cancelledIds -= repoId
        setProgress(repoId, DownloadProgress(DownloadProgress.Status.CHECKING))
        val context = currentCoroutineContext()
        val checkCancelled = {
            context.ensureActive()
            if (repoId in cancelledIds) throw UserCancelledException()
        }
        return try {
            val result = checkAndDownload(config, action, checkCancelled)
            store.updateState(repoId) { it.copy(lastError = null) }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (_: UserCancelledException) {
            SyncResult.Cancelled
        } catch (e: GitHubException.RateLimited) {
            rateLimits.setRateLimitedUntil(rateLimitScope(config), e.resetAtEpochSeconds)
            store.updateState(repoId) { it.copy(lastError = describeError(e)) }
            SyncResult.RateLimited(e.resetAtEpochSeconds)
        } catch (e: Exception) {
            store.updateState(repoId) { it.copy(lastError = describeError(e)) }
            SyncResult.Failed(e)
        } finally {
            cancelledIds -= repoId
            _progress.update { it - repoId }
        }
    }

    private suspend fun checkAndDownload(
        config: GitHubRepoConfig,
        action: SyncAction,
        checkCancelled: () -> Unit
    ): SyncResult {
        val repoId = config.id
        val token = getToken(config)
        val limitedUntil = rateLimits.getRateLimitedUntil(rateLimitScope(config))
        if (limitedUntil > nowMillis() / 1000) {
            throw GitHubException.RateLimited(limitedUntil)
        }
        val oldState = store.get(repoId)?.state ?: return SyncResult.Cancelled
        val check = source.getLatestRelease(
            config, token, oldState.etag.takeIf { action == SyncAction.SYNC }
        )
        checkCancelled()
        val found = when (check) {
            is ReleaseCheck.NotModified -> {
                store.updateState(repoId) { it.copy(lastCheckedAt = nowMillis()) }
                return SyncResult.UpToDate(oldState.availableVersion)
            }
            is ReleaseCheck.Found -> check
        }
        val candidate = found.candidate
        val identity = candidate.identity
        store.updateState(repoId) {
            it.copy(
                lastCheckedAt = nowMillis(), availableVersion = candidate.version,
                availableIdentity = identity
            )
        }
        if (action == SyncAction.SYNC) {
            if (identity == oldState.downloadedIdentity) {
                store.updateState(repoId) { it.copy(etag = found.etag) }
                return SyncResult.UpToDate(candidate.version)
            }
            if (config.syncMode != GitHubSyncMode.AUTO_DOWNLOAD || candidate.assets.isEmpty()) {
                store.updateState(repoId) { it.copy(etag = found.etag) }
                return SyncResult.UpdateAvailable(
                    candidate, identity != oldState.availableIdentity
                )
            }
        } else if (candidate.assets.isEmpty()) {
            throw GitHubException.NoReleases()
        }
        val uris = downloadMutex.withLock { download(config, candidate, token, checkCancelled) }
        store.updateState(repoId) {
            it.copy(
                downloadedVersion = candidate.version, downloadedIdentity = identity,
                downloadedFileUris = uris, etag = found.etag
            )
        }
        return SyncResult.Downloaded(candidate.version, uris)
    }

    private fun download(
        config: GitHubRepoConfig,
        candidate: ReleaseCandidate,
        token: String?,
        checkCancelled: () -> Unit
    ): List<String> {
        downloader.deleteStaleFiles()
        val directory = openDirectory(config.destinationUri)
        return candidate.assets.map { asset ->
            checkCancelled()
            val target = ConflictResolver.resolve(
                directory, asset, candidate.version, config.conflictPolicy, checkCancelled
            )
            if (target !is ConflictResolver.Target.Write) {
                return@map target.directory.uriOf(target.name)
            }
            var startMillis = 0L
            var startBytes = 0L
            var lastMillis = 0L
            val file = try {
                downloader.download(config, asset, token, checkCancelled) { bytes, total ->
                    val now = nowMillis()
                    if (startMillis == 0L) {
                        startMillis = now
                        startBytes = bytes
                    }
                    if (now - lastMillis >= PROGRESS_INTERVAL_MILLIS) {
                        lastMillis = now
                        val elapsed = (now - startMillis).coerceAtLeast(1)
                        setProgress(
                            config.id,
                            DownloadProgress(
                                DownloadProgress.Status.DOWNLOADING, target.name, bytes, total,
                                (bytes - startBytes) * 1000 / elapsed
                            )
                        )
                    }
                }
            } catch (e: UserCancelledException) {
                downloader.partFile(config, asset).delete()
                throw e
            }
            setProgress(
                config.id, DownloadProgress(DownloadProgress.Status.SAVING, target.name)
            )
            val uri = try {
                target.directory.write(target.name, file, target.replace, checkCancelled)
            } catch (e: UserCancelledException) {
                file.delete()
                throw e
            }
            if (target.name.endsWith(".apk", true)) {
                readPackageName(file)?.let { packageName ->
                    store.updateState(config.id) { it.copy(packageName = packageName) }
                }
            }
            file.delete()
            uri
        }
    }

    private fun setProgress(repoId: String, progress: DownloadProgress) {
        _progress.update { it + (repoId to progress) }
    }

    private fun rateLimitScope(config: GitHubRepoConfig): String =
        when (config.authMode) {
            GitHubAuthMode.NONE -> "none"
            GitHubAuthMode.CUSTOM -> config.id
            GitHubAuthMode.GLOBAL ->
                if (secrets.has(SecretStore.GLOBAL_TOKEN)) SecretStore.GLOBAL_TOKEN else "none"
        }

    companion object {
        private const val PROGRESS_INTERVAL_MILLIS = 250
    }
}
