/*
 * nc fork: random access to the APK of an app in apps://.
 */

package me.zhanghai.android.files.nc.apps

import java8.nio.channels.SeekableByteChannel
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.NonWritableChannelException

/**
 * Read-only channel on an installed APK. Lets other apps read it through the file provider (Share,
 * Open with, picking a file) and lets the app open it as an archive.
 */
internal class ApkFileChannel(file: File) : SeekableByteChannel {
    private val channel = RandomAccessFile(file, "r").channel

    override fun read(dst: ByteBuffer): Int = channel.read(dst)

    override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()

    override fun position(): Long = channel.position()

    override fun position(newPosition: Long): SeekableByteChannel {
        channel.position(newPosition)
        return this
    }

    override fun size(): Long = channel.size()

    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

    override fun isOpen(): Boolean = channel.isOpen

    override fun close() {
        channel.close()
    }
}
