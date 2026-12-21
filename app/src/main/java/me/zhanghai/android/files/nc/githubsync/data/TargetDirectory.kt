/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.data

import me.zhanghai.android.files.nc.githubsync.engine.FileConflictPolicy
import me.zhanghai.android.files.nc.githubsync.engine.GitHubAsset
import me.zhanghai.android.files.nc.githubsync.engine.SafeFileNames
import java.io.File
import java.io.IOException

/** The folder where finished downloads go; an interface so that the policies can be tested. */
interface TargetDirectory {
    fun subdirectory(name: String): TargetDirectory

    fun exists(name: String): Boolean

    /** Whether [name] already has the content of [asset], as far as GitHub tells. */
    @Throws(IOException::class)
    fun hasContentOf(name: String, asset: GitHubAsset, checkCancelled: () -> Unit): Boolean

    /**
     * Copies [source] under a temporary name, then renames it, so that [name] is never incomplete.
     *
     * @return the URI of the file
     */
    @Throws(IOException::class)
    fun write(name: String, source: File, replace: Boolean, checkCancelled: () -> Unit): String

    fun uriOf(name: String): String
}

/** Applies a [FileConflictPolicy]. */
object ConflictResolver {
    sealed class Target {
        abstract val directory: TargetDirectory
        abstract val name: String

        class Write(
            override val directory: TargetDirectory,
            override val name: String,
            val replace: Boolean
        ) : Target()

        class AlreadyThere(override val directory: TargetDirectory, override val name: String) :
            Target()
    }

    @Throws(IOException::class)
    fun resolve(
        directory: TargetDirectory,
        asset: GitHubAsset,
        version: String,
        policy: FileConflictPolicy,
        checkCancelled: () -> Unit
    ): Target {
        val name = SafeFileNames.requireSafe(asset.name)
        return when (policy) {
            FileConflictPolicy.OVERWRITE -> Target.Write(directory, name, true)
            FileConflictPolicy.SUBFOLDER_BY_TAG ->
                Target.Write(directory.subdirectory(SafeFileNames.fromTag(version)), name, true)
            FileConflictPolicy.KEEP_BOTH ->
                Target.Write(directory, uniqueName(directory, name), false)
            FileConflictPolicy.SKIP_IF_EXISTS ->
                if (directory.exists(name) &&
                    directory.hasContentOf(name, asset, checkCancelled)) {
                    Target.AlreadyThere(directory, name)
                } else {
                    // Same name but another content: neither skipped nor destroyed.
                    Target.Write(directory, uniqueName(directory, name), false)
                }
        }
    }

    private fun uniqueName(directory: TargetDirectory, name: String): String {
        if (!directory.exists(name)) return name
        val extensionStart = if (name.endsWith(".tar.gz", true)) name.length - 7
            else name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        for (index in 1..10_000) {
            val candidate = name.substring(0, extensionStart) + " ($index)" +
                name.substring(extensionStart)
            if (!directory.exists(candidate)) return candidate
        }
        throw IOException("No free name for $name")
    }
}
