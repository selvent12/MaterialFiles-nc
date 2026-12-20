package me.zhanghai.android.files.nc.share

import java8.nio.file.Files
import java8.nio.file.LinkOption
import java8.nio.file.Path
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.file.isInAppPrivateDir
import me.zhanghai.android.files.provider.common.createDirectories
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.isDirectory
import me.zhanghai.android.files.provider.common.isRegularFile
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.size
import java.io.IOException

data class SendSourceItem(
    val id: String,
    val path: Path,
    val relativeName: String,
    val size: Long,
    val mimeType: String
)

object LocalSendPaths {
    private const val MAX_WALK_DEPTH = 32
    private const val MAX_SEGMENT_UTF8_BYTES = 255
    private const val MAX_UNIQUE_ATTEMPTS = 10_000

    fun expandSources(sources: List<Path>): List<SendSourceItem> {
        val result = mutableListOf<SendSourceItem>()
        val usedRelativeNames = HashSet<String>()
        var nextId = 1

        fun allocateUniqueRelativeName(preferred: String): String {
            if (usedRelativeNames.add(preferred)) {
                return preferred
            }
            val slashIndex = preferred.lastIndexOf('/')
            val prefix = if (slashIndex >= 0) preferred.substring(0, slashIndex + 1) else ""
            val leaf = if (slashIndex >= 0) preferred.substring(slashIndex + 1) else preferred
            val (stem, ext) = splitStemAndExtension(leaf)
            for (index in 1..MAX_UNIQUE_ATTEMPTS) {
                val candidate = "$prefix$stem ($index)$ext"
                if (usedRelativeNames.add(candidate)) {
                    return candidate
                }
            }
            return preferred
        }

        fun addFile(path: Path, rawRelativeName: String) {
            val size = try {
                path.size()
            } catch (_: IOException) {
                return
            }
            if (size < 0L) {
                return
            }
            val relativeName = allocateUniqueRelativeName(rawRelativeName)
            val mimeType = MimeType.guessFromPath(relativeName).value
            result += SendSourceItem(
                id = "f${nextId++}",
                path = path,
                relativeName = relativeName,
                size = size,
                mimeType = mimeType
            )
        }

        fun walkDirectory(dir: Path, relativePrefix: String, depth: Int) {
            if (depth > MAX_WALK_DEPTH) {
                return
            }
            val children = try {
                dir.newDirectoryStream().use { stream ->
                    stream.toList().sortedBy { it.fileName?.toString().orEmpty() }
                }
            } catch (_: IOException) {
                return
            }
            for (child in children) {
                val childName = sanitizeSegment(child.fileName?.toString()) ?: continue
                if (isSymbolicLinkSafe(child)) {
                    continue
                }
                val childRelative = "$relativePrefix/$childName"
                if (child.isDirectory(LinkOption.NOFOLLOW_LINKS)) {
                    walkDirectory(child, childRelative, depth + 1)
                } else if (child.isRegularFile(LinkOption.NOFOLLOW_LINKS)) {
                    addFile(child, childRelative)
                }
            }
        }

        for (source in sources) {
            val baseName = sanitizeSegment(source.fileName?.toString()) ?: "file"
            if (source.isDirectory()) {
                walkDirectory(source, baseName, 1)
            } else if (source.isRegularFile() || source.exists()) {
                addFile(source, baseName)
            }
        }

        return result
    }

    fun validateRelativePath(fileName: String): List<String>? {
        if (fileName.isEmpty() ||
            fileName.startsWith('/') ||
            fileName.endsWith('/') ||
            fileName.indexOf('\\') >= 0 ||
            fileName.indexOf('\u0000') >= 0
        ) {
            return null
        }
        val segments = fileName.split('/')
        if (segments.isEmpty()) {
            return null
        }
        for (segment in segments) {
            if (segment.isEmpty() || segment == "." || segment == "..") {
                return null
            }
            if (segment.toByteArray(Charsets.UTF_8).size > MAX_SEGMENT_UTF8_BYTES) {
                return null
            }
            for (ch in segment) {
                if (ch.code < 0x20 || ch == '\u007F') {
                    return null
                }
            }
        }
        return segments
    }

    @Throws(IOException::class)
    fun resolveUniqueTarget(baseDir: Path, segments: List<String>): Path {
        if (segments.isEmpty()) {
            throw IOException("Empty target path segments")
        }
        if (baseDir.isInAppPrivateDir()) {
            throw IOException("Refusing to write to app private directory")
        }

        var parentDir = baseDir
        for (i in 0 until segments.size - 1) {
            parentDir = parentDir.resolve(segments[i])
            if (parentDir.isInAppPrivateDir()) {
                throw IOException("Refusing to write to app private directory")
            }
        }
        if (!parentDir.exists()) {
            parentDir.createDirectories()
        }

        val leafName = segments.last()
        var candidate = parentDir.resolve(leafName)
        if (candidate.isInAppPrivateDir()) {
            throw IOException("Refusing to write to app private directory")
        }
        if (!candidate.exists()) {
            return candidate
        }

        val (stem, ext) = splitStemAndExtension(leafName)
        for (index in 1..MAX_UNIQUE_ATTEMPTS) {
            candidate = parentDir.resolve("$stem ($index)$ext")
            if (candidate.isInAppPrivateDir()) {
                throw IOException("Refusing to write to app private directory")
            }
            if (!candidate.exists()) {
                return candidate
            }
        }
        throw IOException("Unable to allocate unique target path for $leafName")
    }

    private fun isSymbolicLinkSafe(path: Path): Boolean =
        try {
            Files.isSymbolicLink(path)
        } catch (_: Exception) {
            false
        }

    private fun sanitizeSegment(name: String?): String? {
        val trimmed = name?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") {
            return null
        }
        if (trimmed.indexOf('/') >= 0 || trimmed.indexOf('\\') >= 0 || trimmed.indexOf('\u0000') >= 0) {
            return null
        }
        return trimmed
    }

    private fun splitStemAndExtension(fileName: String): Pair<String, String> {
        val dotIndex = fileName.lastIndexOf('.')
        return if (dotIndex > 0) {
            fileName.substring(0, dotIndex) to fileName.substring(dotIndex)
        } else {
            fileName to ""
        }
    }
}
