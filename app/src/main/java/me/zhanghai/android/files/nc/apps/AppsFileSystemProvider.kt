/*
 * nc fork: installed apps shown as files (apps:// provider).
 *
 * apps:///          user apps, one file each, plus the "System" directory
 * apps:///System/   system apps
 *
 * An app with a single APK is "Name_version.apk"; an app split in several APKs is
 * "Name_version.zip" holding all of them. Everything is read-only: exporting an app is the normal
 * copy of a file, to any place the file list can write to (local, USB, SMB...).
 */

package me.zhanghai.android.files.nc.apps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.AccessDeniedException
import java8.nio.file.AccessMode
import java8.nio.file.CopyOption
import java8.nio.file.DirectoryStream
import java8.nio.file.FileStore
import java8.nio.file.FileSystem
import java8.nio.file.FileSystemAlreadyExistsException
import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.OpenOption
import java8.nio.file.Path
import java8.nio.file.ProviderMismatchException
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileAttribute
import java8.nio.file.attribute.FileAttributeView
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.common.AbstractPathObservable
import me.zhanghai.android.files.provider.common.IsDirectoryException
import me.zhanghai.android.files.provider.common.PathListDirectoryStream
import me.zhanghai.android.files.provider.common.PathObservable
import me.zhanghai.android.files.provider.common.PathObservableProvider
import me.zhanghai.android.files.provider.common.ReadOnlyFileSystemException
import me.zhanghai.android.files.provider.common.Searchable
import me.zhanghai.android.files.provider.common.WalkFileTreeSearchable
import me.zhanghai.android.files.provider.common.toAccessModes
import me.zhanghai.android.files.provider.common.toOpenOptions
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI

/** What a path of apps:// points to. */
internal sealed class AppsNode {
    class Directory(val isSystem: Boolean) : AppsNode()

    class App(val app: InstalledApp) : AppsNode()

    companion object {
        @Throws(NoSuchFileException::class)
        fun of(path: AppsPath): AppsNode {
            val names = path.nameStrings
            return when {
                names.isEmpty() -> Directory(false)
                names == listOf(InstalledApps.SYSTEM_DIRECTORY_NAME) -> Directory(true)
                names.size == 1 -> InstalledApps.find(false, names[0])?.let { App(it) }
                names.size == 2 && names[0] == InstalledApps.SYSTEM_DIRECTORY_NAME ->
                    InstalledApps.find(true, names[1])?.let { App(it) }
                else -> null
            } ?: throw NoSuchFileException(path.toString())
        }
    }
}

object AppsFileSystemProvider : FileSystemProvider(), PathObservableProvider, Searchable {
    private const val SCHEME = "apps"

    internal val fileSystem = AppsFileSystem(this)

    /** The root of apps://, opened from the navigation drawer. */
    val rootPath: Path
        get() = fileSystem.rootDirectory

    override fun getScheme(): String = SCHEME

    override fun newFileSystem(uri: URI, env: Map<String, *>): FileSystem {
        uri.requireSameScheme()
        throw FileSystemAlreadyExistsException()
    }

    override fun getFileSystem(uri: URI): FileSystem {
        uri.requireSameScheme()
        return fileSystem
    }

    override fun getPath(uri: URI): Path {
        uri.requireSameScheme()
        return fileSystem.getPath(uri.path?.takeIf { it.isNotEmpty() } ?: "/")
    }

    private fun URI.requireSameScheme() {
        val scheme = scheme
        require(scheme == SCHEME) { "URI scheme $scheme must be $SCHEME" }
    }

    private fun Path.asAppsPath(): AppsPath =
        this as? AppsPath ?: throw ProviderMismatchException(toString())

    private fun requireReadOnlyOptions(path: AppsPath, options: Collection<OpenOption>) {
        if (options.any {
                it == StandardOpenOption.WRITE || it == StandardOpenOption.APPEND ||
                    it == StandardOpenOption.CREATE || it == StandardOpenOption.CREATE_NEW ||
                    it == StandardOpenOption.TRUNCATE_EXISTING ||
                    it == StandardOpenOption.DELETE_ON_CLOSE
            }) {
            throw ReadOnlyFileSystemException(path.toString())
        }
        val openOptions = options.toSet().toOpenOptions()
        if (openOptions.write || openOptions.append || openOptions.create ||
            openOptions.createNew || openOptions.truncateExisting || openOptions.deleteOnClose) {
            throw ReadOnlyFileSystemException(path.toString())
        }
    }

    @Throws(IOException::class)
    override fun newInputStream(file: Path, vararg options: OpenOption): InputStream {
        val path = file.asAppsPath()
        requireReadOnlyOptions(path, options.asList())
        return when (val node = AppsNode.of(path)) {
            is AppsNode.Directory -> throw IsDirectoryException(path.toString())
            is AppsNode.App -> node.app.open()
        }
    }

    override fun newOutputStream(file: Path, vararg options: OpenOption): OutputStream {
        throw ReadOnlyFileSystemException(file.asAppsPath().toString())
    }

    override fun newByteChannel(
        file: Path,
        options: Set<OpenOption>,
        vararg attributes: FileAttribute<*>
    ): SeekableByteChannel {
        val path = file.asAppsPath()
        requireReadOnlyOptions(path, options)
        return when (val node = AppsNode.of(path)) {
            is AppsNode.Directory -> throw IsDirectoryException(path.toString())
            is AppsNode.App -> node.app.openChannel()
        }
    }

    @Throws(IOException::class)
    override fun newDirectoryStream(
        directory: Path,
        filter: DirectoryStream.Filter<in Path>
    ): DirectoryStream<Path> {
        val path = directory.asAppsPath()
        val node = AppsNode.of(path) as? AppsNode.Directory
            ?: throw java8.nio.file.NotDirectoryException(path.toString())
        val children = mutableListOf<Path>()
        if (!node.isSystem) {
            children.add(path.resolve(InstalledApps.SYSTEM_DIRECTORY_NAME))
        }
        InstalledApps.list(node.isSystem).mapTo(children) { path.resolve(it.fileName) }
        return PathListDirectoryStream(children, filter)
    }

    override fun createDirectory(directory: Path, vararg attributes: FileAttribute<*>) {
        throw ReadOnlyFileSystemException(directory.asAppsPath().toString())
    }

    override fun delete(path: Path) {
        throw ReadOnlyFileSystemException(path.asAppsPath().toString())
    }

    override fun copy(source: Path, target: Path, vararg options: CopyOption) {
        // Copying out of apps:// is a foreign copy (Path.copyTo); this is a copy inside it.
        throw ReadOnlyFileSystemException(target.asAppsPath().toString())
    }

    override fun move(source: Path, target: Path, vararg options: CopyOption) {
        throw ReadOnlyFileSystemException(source.asAppsPath().toString())
    }

    override fun isSameFile(path: Path, path2: Path): Boolean {
        path.asAppsPath()
        return path2 is AppsPath && path.toAbsolutePath().normalize() ==
            path2.toAbsolutePath().normalize()
    }

    override fun isHidden(path: Path): Boolean {
        path.asAppsPath()
        return false
    }

    override fun getFileStore(path: Path): FileStore {
        path.asAppsPath()
        throw UnsupportedOperationException()
    }

    @Throws(IOException::class)
    override fun checkAccess(path: Path, vararg modes: AccessMode) {
        val appsPath = path.asAppsPath()
        AppsNode.of(appsPath)
        val accessModes = modes.toAccessModes()
        if (accessModes.write || accessModes.execute) {
            throw AccessDeniedException(appsPath.toString())
        }
    }

    override fun <V : FileAttributeView> getFileAttributeView(
        path: Path,
        type: Class<V>,
        vararg options: LinkOption
    ): V? {
        if (!type.isAssignableFrom(AppsFileAttributeView::class.java)) {
            return null
        }
        @Suppress("UNCHECKED_CAST")
        return AppsFileAttributeView(path.asAppsPath()) as V
    }

    @Throws(IOException::class)
    override fun <A : BasicFileAttributes> readAttributes(
        path: Path,
        type: Class<A>,
        vararg options: LinkOption
    ): A {
        if (!type.isAssignableFrom(AppsFileAttributes::class.java)) {
            throw UnsupportedOperationException(type.toString())
        }
        @Suppress("UNCHECKED_CAST")
        return AppsFileAttributeView(path.asAppsPath()).readAttributes() as A
    }

    override fun readAttributes(
        path: Path,
        attributes: String,
        vararg options: LinkOption
    ): Map<String, Any> {
        path.asAppsPath()
        throw UnsupportedOperationException()
    }

    override fun setAttribute(path: Path, attribute: String, value: Any, vararg options: LinkOption) {
        throw ReadOnlyFileSystemException(path.asAppsPath().toString())
    }

    override fun observe(path: Path, intervalMillis: Long): PathObservable {
        path.asAppsPath()
        return AppsPathObservable(intervalMillis)
    }

    @Throws(IOException::class)
    override fun search(
        directory: Path,
        query: String,
        intervalMillis: Long,
        listener: (List<Path>) -> Unit
    ) {
        directory.asAppsPath()
        WalkFileTreeSearchable.search(directory, query, intervalMillis, listener)
    }
}

/** Refreshes the list when an app is installed, updated or removed. */
private class AppsPathObservable(intervalMillis: Long) : AbstractPathObservable(intervalMillis) {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            InstalledApps.invalidate()
            notifyObservers()
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            application, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onCloseLocked() {
        application.unregisterReceiver(receiver)
    }
}
