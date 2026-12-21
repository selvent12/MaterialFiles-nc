/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.data

import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.file.isInAppPrivateDir
import me.zhanghai.android.files.nc.githubsync.engine.GitHubAsset
import me.zhanghai.android.files.provider.common.createDirectory
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.isDirectory
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.size
import java.io.File
import java.io.IOException
import java.net.URI

/** Any folder NC can write to: local, SD card or a local-network storage. */
class PathTargetDirectory(private val path: Path) : TargetDirectory {
    override fun subdirectory(name: String): TargetDirectory =
        PathTargetDirectory(path.resolve(name))

    override fun exists(name: String): Boolean = path.resolve(name).exists()

    override fun hasContentOf(
        name: String,
        asset: GitHubAsset,
        checkCancelled: () -> Unit
    ): Boolean {
        val file = path.resolve(name)
        if (file.isDirectory()) return false
        if (asset.size == null || file.size() != asset.size) return false
        val expected = asset.sha256 ?: return true
        val digest = AssetDownloader.sha256()
        file.newInputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().toHex() == expected
    }

    override fun write(
        name: String,
        source: File,
        replace: Boolean,
        checkCancelled: () -> Unit
    ): String {
        if (path.isInAppPrivateDir()) {
            throw IOException("Refusing to write to app private directory")
        }
        createDirectories(path)
        val target = path.resolve(name)
        val temporary = path.resolve(".$name.part")
        var isMoved = false
        try {
            temporary.deleteIfExists()
            source.inputStream().use { input ->
                temporary.newOutputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        checkCancelled()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (temporary.size() != source.length()) {
                throw IOException("Incomplete copy of $name")
            }
            if (replace) {
                temporary.moveTo(target, StandardCopyOption.REPLACE_EXISTING)
            } else {
                temporary.moveTo(target)
            }
            isMoved = true
        } finally {
            if (!isMoved) {
                try {
                    temporary.deleteIfExists()
                } catch (e: IOException) {
                    e.printStackTrace()
                }
            }
        }
        return target.toUri().toString()
    }

    override fun uriOf(name: String): String = path.resolve(name).toUri().toString()

    /** Not Files.createDirectories(): it needs Path.iterator(), which the paths of NC lack. */
    private fun createDirectories(directory: Path) {
        if (directory.isDirectory()) return
        directory.parent?.let { createDirectories(it) }
        try {
            directory.createDirectory()
        } catch (e: IOException) {
            // Another download may have created it meanwhile.
            if (!directory.isDirectory()) throw e
        }
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024

        @Throws(IOException::class)
        fun open(uri: String): PathTargetDirectory =
            PathTargetDirectory(
                try {
                    Paths.get(URI.create(uri))
                } catch (e: RuntimeException) {
                    throw IOException("Destination folder is not available", e)
                }
            )
    }
}
