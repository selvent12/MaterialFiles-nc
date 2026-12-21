/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.data

import me.zhanghai.android.files.nc.githubsync.engine.GitHubAsset
import me.zhanghai.android.files.nc.githubsync.engine.GitHubException
import me.zhanghai.android.files.nc.githubsync.engine.GitHubReleaseSource
import me.zhanghai.android.files.nc.githubsync.engine.GitHubRepoConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Downloads an asset to a `.part` file of the app's cache and checks it. Only a complete file is
 * then copied to its destination, see [TargetDirectory].
 */
class AssetDownloader(
    private val directory: File,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    fun partFile(config: GitHubRepoConfig, asset: GitHubAsset): File {
        // A changed asset gets another file, so a resumed download never mixes two versions.
        val key = listOf(
            config.id, asset.id, asset.name, asset.updatedAt, asset.digest, asset.size
        ).joinToString("|")
        return File(directory, sha256().digest(key.toByteArray()).toHex().take(32) + ".part")
    }

    /**
     * @param checkCancelled throws to stop. The file is kept, so that the download can resume;
     * the caller deletes it if it should not.
     */
    @Throws(IOException::class)
    fun download(
        source: GitHubReleaseSource,
        config: GitHubRepoConfig,
        asset: GitHubAsset,
        token: String?,
        checkCancelled: () -> Unit,
        onProgress: (bytes: Long, total: Long?) -> Unit
    ): File {
        directory.mkdirs()
        val file = partFile(config, asset)
        // Source archives are generated anew by each request and have no size to check.
        if (asset.isSourceArchive) file.delete()
        val expectedSize = asset.size
        if (expectedSize != null && file.length() > expectedSize) file.delete()
        if (expectedSize == null || file.length() < expectedSize || !file.exists()) {
            transfer(source, config, asset, token, file, checkCancelled, onProgress)
        }
        verify(asset, file, checkCancelled)
        return file
    }

    private fun transfer(
        source: GitHubReleaseSource,
        config: GitHubRepoConfig,
        asset: GitHubAsset,
        token: String?,
        file: File,
        checkCancelled: () -> Unit,
        onProgress: (bytes: Long, total: Long?) -> Unit
    ) {
        checkCancelled()
        val existingSize = file.length()
        var response = source.openAsset(config, asset, token, existingSize)
        if (response.statusCode == 416 || (response.statusCode == 206 &&
                response.header("Content-Range")?.startsWith("bytes $existingSize-") != true)) {
            response.close()
            file.delete()
            response = source.openAsset(config, asset, token)
        }
        response.use {
            val isResumed = response.statusCode == 206
            if (!isResumed && response.statusCode != 200) {
                throw GitHubException.Http(response.statusCode)
            }
            var size = if (isResumed) existingSize else 0
            val total = asset.size
                ?: response.header("Content-Length")?.toLongOrNull()?.let { size + it }
            onProgress(size, total)
            FileOutputStream(file, isResumed).use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    checkCancelled()
                    val count = response.body.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    size += count
                    if (total != null && size > total) break
                    onProgress(size, total)
                }
                output.fd.sync()
            }
            if (total != null && size > total) {
                file.delete()
                throw GitHubException.IntegrityCheckFailed("Size mismatch")
            }
            if (total != null && size < total) {
                // Kept, to be resumed.
                throw IOException("Connection closed after $size of $total bytes")
            }
        }
    }

    private fun verify(asset: GitHubAsset, file: File, checkCancelled: () -> Unit) {
        val expected = asset.sha256 ?: return
        if (sha256(file, checkCancelled) != expected) {
            file.delete()
            throw GitHubException.IntegrityCheckFailed("SHA-256 mismatch")
        }
    }

    /** Forgets downloads that were interrupted long ago. */
    fun deleteStaleFiles() {
        val limit = nowMillis() - STALE_MILLIS
        directory.listFiles()?.forEach { if (it.lastModified() < limit) it.delete() }
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val STALE_MILLIS = 7 * 24 * 60 * 60 * 1000L

        fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")

        fun sha256(file: File, checkCancelled: () -> Unit): String =
            file.inputStream().use { input ->
                val digest = sha256()
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    checkCancelled()
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
                digest.digest().toHex()
            }
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

internal fun String.hexToBytes(): ByteArray =
    ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
