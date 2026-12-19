/*
 * nc fork: installed apps shown as files (apps:// provider).
 */

package me.zhanghai.android.files.nc.apps

import android.os.Parcelable
import java8.nio.file.NoSuchFileException
import java8.nio.file.attribute.BasicFileAttributeView
import java8.nio.file.attribute.FileTime
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.provider.common.AbstractBasicFileAttributes
import me.zhanghai.android.files.provider.common.BasicFileType
import me.zhanghai.android.files.provider.common.FileTimeParceler
import java.io.IOException

@Parcelize
internal class AppsFileAttributes(
    override val lastModifiedTime: @WriteWith<FileTimeParceler> FileTime,
    override val lastAccessTime: @WriteWith<FileTimeParceler> FileTime,
    override val creationTime: @WriteWith<FileTimeParceler> FileTime,
    override val type: BasicFileType,
    override val size: Long,
    override val fileKey: Parcelable
) : AbstractBasicFileAttributes() {
    companion object {
        fun directory(path: AppsPath): AppsFileAttributes {
            val time = FileTime.fromMillis(0)
            return AppsFileAttributes(time, time, time, BasicFileType.DIRECTORY, 0, path)
        }

        fun app(path: AppsPath, app: InstalledApp): AppsFileAttributes {
            val updated = FileTime.fromMillis(app.lastUpdateTime)
            return AppsFileAttributes(
                updated, updated, FileTime.fromMillis(app.firstInstallTime),
                BasicFileType.REGULAR_FILE, app.size, path
            )
        }
    }
}

internal class AppsFileAttributeView(private val path: AppsPath) : BasicFileAttributeView {
    override fun name(): String = NAME

    @Throws(IOException::class)
    override fun readAttributes(): AppsFileAttributes =
        when (val node = AppsNode.of(path)) {
            is AppsNode.Directory -> AppsFileAttributes.directory(path)
            is AppsNode.App -> {
                if (!node.app.apkFiles.all { it.isFile }) {
                    throw NoSuchFileException(path.toString())
                }
                AppsFileAttributes.app(path, node.app)
            }
        }

    override fun setTimes(
        lastModifiedTime: FileTime?,
        lastAccessTime: FileTime?,
        createTime: FileTime?
    ) {
        throw UnsupportedOperationException()
    }

    companion object {
        private const val NAME = "apps"

        val SUPPORTED_NAMES = setOf("basic", NAME)
    }
}
