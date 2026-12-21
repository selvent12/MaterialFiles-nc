/*
 * nc fork: GitHub Downloads. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Ported from Obtainium (https://github.com/ImranR98/Obtainium), Copyright Imran R. and
 * contributors, GPL-3.0. See docs/obtainium-sync/SYNC_PLAYBOOK.md.
 */

package me.zhanghai.android.files.nc.githubsync.engine

/** File names that come from GitHub are not trusted. */
object SafeFileNames {
    private const val MAX_UTF8_BYTES = 200
    private val FORBIDDEN = Regex("[\\x00-\\x1f\\x7f:*?\"<>|]")

    /** @throws GitHubException.UnsafeFileName for anything that is more than a plain name */
    @Throws(GitHubException.UnsafeFileName::class)
    fun requireSafe(name: String): String {
        if (name.isBlank() || name.trim() == "." || name.trim() == ".." ||
            name.any { it == '/' || it == '\\' || it == '\u0000' } ||
            name.toByteArray(Charsets.UTF_8).size > MAX_UTF8_BYTES) {
            throw GitHubException.UnsafeFileName()
        }
        // Not accepted on SD cards and SMB shares.
        return name.replace(FORBIDDEN, "_")
    }

    /** A folder or archive name for a tag, which may contain slashes. */
    fun fromTag(tag: String): String {
        val name = tag.replace('/', '_').replace('\\', '_').replace(FORBIDDEN, "_")
            .trim().trim('.').take(60)
        return name.ifEmpty { "release" }
    }
}
