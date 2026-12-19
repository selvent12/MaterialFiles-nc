/*
 * nc fork: installed apps shown as files (apps:// provider).
 */

package me.zhanghai.android.files.nc.apps

import java8.nio.channels.SeekableByteChannel
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.ClosedChannelException
import java.nio.channels.FileChannel
import java.nio.channels.NonWritableChannelException
import java.util.Calendar
import java.util.zip.CRC32

/**
 * Writes a ZIP of the APKs of an app while it is being read, without a temporary file.
 *
 * Entries are STORED (APKs are already compressed), so the size of the ZIP is known before it is
 * written and the copy progress is exact. The CRC of each APK is read just before its entry.
 */
internal object SplitApkZip {
    class Entry(val name: String, val file: File) {
        val nameBytes: ByteArray = name.toByteArray(Charsets.UTF_8)
        val size: Long = file.length()
        val lastModified: Long = file.lastModified()
    }

    private const val LOCAL_HEADER_SIZE = 30
    private const val CENTRAL_HEADER_SIZE = 46
    private const val END_SIZE = 22
    private const val MAX_32 = 0xFFFFFFFFL

    fun size(entries: List<Entry>): Long =
        entries.sumOf {
            LOCAL_HEADER_SIZE + CENTRAL_HEADER_SIZE + 2L * it.nameBytes.size + it.size
        } + END_SIZE

    @Throws(IOException::class)
    private fun checkZip32Limits(entries: List<Entry>) {
        if (size(entries) >= MAX_32 || entries.size >= 0xFFFF) {
            throw IOException("Too large for a ZIP file without ZIP64")
        }
    }

    @Throws(IOException::class)
    fun open(entries: List<Entry>): InputStream {
        checkZip32Limits(entries)
        return ZipStream(entries)
    }

    @Throws(IOException::class)
    fun openChannel(entries: List<Entry>): SeekableByteChannel {
        checkZip32Limits(entries)
        return ZipChannel(entries)
    }

    private class ZipStream(private val entries: List<Entry>) : InputStream() {
        private val crcs = LongArray(entries.size)
        private val offsets = LongArray(entries.size)
        private var index = -1
        private var offset = 0L

        private var header: ByteArray? = null
        private var headerPosition = 0
        private var data: InputStream? = null
        private var dataRemaining = 0L
        private var isFinished = false
        private var isClosed = false

        override fun read(): Int {
            val buffer = ByteArray(1)
            return if (read(buffer, 0, 1) < 0) -1 else buffer[0].toInt() and 0xFF
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (isClosed) {
                throw IOException("Stream closed")
            }
            if (len == 0) {
                return 0
            }
            while (true) {
                val header = header
                if (header != null) {
                    if (headerPosition < header.size) {
                        val count = minOf(len, header.size - headerPosition)
                        System.arraycopy(header, headerPosition, b, off, count)
                        headerPosition += count
                        offset += count
                        return count
                    }
                    this.header = null
                }
                val data = data
                if (data != null) {
                    if (dataRemaining > 0) {
                        val count = data.read(b, off, minOf(len.toLong(), dataRemaining).toInt())
                        if (count < 0) {
                            throw IOException("${entries[index].file} changed while being read")
                        }
                        dataRemaining -= count
                        offset += count
                        return count
                    }
                    data.close()
                    this.data = null
                }
                if (isFinished) {
                    return -1
                }
                next()
            }
        }

        @Throws(IOException::class)
        private fun next() {
            ++index
            if (index < entries.size) {
                val entry = entries[index]
                crcs[index] = crc32(entry)
                offsets[index] = offset
                header = localHeader(entry, crcs[index])
                headerPosition = 0
                data = FileInputStream(entry.file)
                dataRemaining = entry.size
            } else {
                header = centralDirectoryAndEnd(entries, crcs, offsets, offset)
                headerPosition = 0
                isFinished = true
            }
        }

        override fun close() {
            isClosed = true
            data?.close()
            data = null
        }
    }

    /**
     * Read-only [SeekableByteChannel] backed by the deterministic STORED ZIP layout. CRCs are
     * computed lazily on demand without loading APKs into memory, and at most one underlying
     * [FileChannel] is kept open at a time.
     */
    private class ZipChannel(private val entries: List<Entry>) : SeekableByteChannel {
        private val lock = Any()
        private val localOffsets = LongArray(entries.size)
        private val dataOffsets = LongArray(entries.size)
        private val entryEndOffsets = LongArray(entries.size)
        private val centralDirOffset: Long
        private val totalSize: Long

        private val crcs = LongArray(entries.size) { -1L }
        private val localHeaders = arrayOfNulls<ByteArray>(entries.size)
        private var centralDirAndEnd: ByteArray? = null

        private var currentDataIndex = -1
        private var currentDataChannel: FileChannel? = null
        private var pos = 0L
        private var open = true

        init {
            var cursor = 0L
            for (i in entries.indices) {
                val entry = entries[i]
                localOffsets[i] = cursor
                cursor += LOCAL_HEADER_SIZE + entry.nameBytes.size
                dataOffsets[i] = cursor
                cursor += entry.size
                entryEndOffsets[i] = cursor
            }
            centralDirOffset = cursor
            val centralSize = entries.sumOf { CENTRAL_HEADER_SIZE + it.nameBytes.size }.toLong()
            totalSize = centralDirOffset + centralSize + END_SIZE
        }

        @Throws(ClosedChannelException::class)
        private fun ensureOpen() {
            if (!open) {
                throw ClosedChannelException()
            }
        }

        @Throws(IOException::class)
        private fun getCrc(index: Int): Long {
            var crc = crcs[index]
            if (crc < 0) {
                crc = crc32(entries[index])
                crcs[index] = crc
            }
            return crc
        }

        @Throws(IOException::class)
        private fun getLocalHeader(index: Int): ByteArray {
            var header = localHeaders[index]
            if (header == null) {
                header = localHeader(entries[index], getCrc(index))
                localHeaders[index] = header
            }
            return header
        }

        @Throws(IOException::class)
        private fun getCentralDirAndEnd(): ByteArray {
            var cd = centralDirAndEnd
            if (cd == null) {
                for (i in entries.indices) {
                    getCrc(i)
                }
                cd = centralDirectoryAndEnd(entries, crcs, localOffsets, centralDirOffset)
                centralDirAndEnd = cd
            }
            return cd
        }

        @Throws(IOException::class)
        private fun getDataChannel(index: Int): FileChannel {
            val existing = currentDataChannel
            if (currentDataIndex == index && existing != null && existing.isOpen) {
                return existing
            }
            closeDataChannel()
            val channel = RandomAccessFile(entries[index].file, "r").channel
            currentDataIndex = index
            currentDataChannel = channel
            return channel
        }

        private fun closeDataChannel() {
            val existing = currentDataChannel
            currentDataChannel = null
            currentDataIndex = -1
            if (existing != null) {
                try {
                    existing.close()
                } catch (ignored: IOException) {
                }
            }
        }

        @Throws(IOException::class)
        override fun read(dst: ByteBuffer): Int {
            synchronized(lock) {
                ensureOpen()
                if (!dst.hasRemaining()) {
                    return 0
                }
                if (pos >= totalSize) {
                    return -1
                }
                if (pos >= centralDirOffset) {
                    val cd = getCentralDirAndEnd()
                    val offsetInCd = (pos - centralDirOffset).toInt()
                    val count = minOf(dst.remaining(), cd.size - offsetInCd)
                    dst.put(cd, offsetInCd, count)
                    pos += count
                    return count
                }
                var index = 0
                while (index < entries.size && pos >= entryEndOffsets[index]) {
                    ++index
                }
                if (pos < dataOffsets[index]) {
                    val header = getLocalHeader(index)
                    val offsetInHeader = (pos - localOffsets[index]).toInt()
                    val count = minOf(dst.remaining(), header.size - offsetInHeader)
                    dst.put(header, offsetInHeader, count)
                    pos += count
                    return count
                }
                val entry = entries[index]
                val offsetInFile = pos - dataOffsets[index]
                val remainingInEntry = entry.size - offsetInFile
                val maxRead = minOf(dst.remaining().toLong(), remainingInEntry).toInt()
                val channel = getDataChannel(index)
                val oldLimit = dst.limit()
                dst.limit(dst.position() + maxRead)
                val count = try {
                    channel.read(dst, offsetInFile)
                } finally {
                    dst.limit(oldLimit)
                }
                if (count < 0) {
                    throw IOException("${entry.file} changed while being read")
                }
                pos += count
                return count
            }
        }

        override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()

        @Throws(IOException::class)
        override fun position(): Long = synchronized(lock) {
            ensureOpen()
            pos
        }

        @Throws(IOException::class)
        override fun position(newPosition: Long): SeekableByteChannel = synchronized(lock) {
            ensureOpen()
            if (newPosition < 0) {
                throw IllegalArgumentException("Negative position: $newPosition")
            }
            pos = newPosition
            this
        }

        @Throws(IOException::class)
        override fun size(): Long = synchronized(lock) {
            ensureOpen()
            totalSize
        }

        override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

        override fun isOpen(): Boolean = synchronized(lock) { open }

        override fun close() {
            synchronized(lock) {
                if (!open) {
                    return
                }
                open = false
                closeDataChannel()
            }
        }
    }

    @Throws(IOException::class)
    private fun crc32(entry: Entry): Long {
        val crc = CRC32()
        val buffer = ByteArray(64 * 1024)
        var remaining = entry.size
        FileInputStream(entry.file).use { input ->
            while (remaining > 0) {
                if (Thread.interrupted()) {
                    throw InterruptedIOException()
                }
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count < 0) {
                    throw IOException("${entry.file} changed while being read")
                }
                crc.update(buffer, 0, count)
                remaining -= count
            }
        }
        return crc.value
    }

    private fun localHeader(entry: Entry, crc: Long): ByteArray =
        buffer(LOCAL_HEADER_SIZE + entry.nameBytes.size).apply {
            putInt(0x04034b50)
            putShort(10) // version needed: stored
            putShort(flags(entry))
            putShort(0) // method: stored
            putDosTime(entry.lastModified)
            putInt(crc.toInt())
            putInt(entry.size.toInt())
            putInt(entry.size.toInt())
            putShort(entry.nameBytes.size.toShort())
            putShort(0) // extra field
            put(entry.nameBytes)
        }.array()

    private fun centralDirectoryAndEnd(
        entries: List<Entry>,
        crcs: LongArray,
        offsets: LongArray,
        centralDirOffset: Long
    ): ByteArray {
        val centralSize = entries.sumOf { CENTRAL_HEADER_SIZE + it.nameBytes.size }
        return buffer(centralSize + END_SIZE).apply {
            entries.forEachIndexed { i, entry ->
                putInt(0x02014b50)
                putShort(20) // version made by
                putShort(10) // version needed
                putShort(flags(entry))
                putShort(0)
                putDosTime(entry.lastModified)
                putInt(crcs[i].toInt())
                putInt(entry.size.toInt())
                putInt(entry.size.toInt())
                putShort(entry.nameBytes.size.toShort())
                putShort(0) // extra field
                putShort(0) // comment
                putShort(0) // disk
                putShort(0) // internal attributes
                putInt(0) // external attributes
                putInt(offsets[i].toInt())
                put(entry.nameBytes)
            }
            putInt(0x06054b50)
            putShort(0)
            putShort(0)
            putShort(entries.size.toShort())
            putShort(entries.size.toShort())
            putInt(centralSize)
            putInt(centralDirOffset.toInt())
            putShort(0) // comment
        }.array()
    }

    private fun buffer(size: Int): ByteBuffer =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    /** Bit 11: the name is UTF-8 (only set when it is not plain ASCII). */
    private fun flags(entry: Entry): Short =
        (if (entry.nameBytes.any { it < 0 }) 0x0800 else 0).toShort()

    private fun ByteBuffer.putDosTime(millis: Long) {
        val calendar = Calendar.getInstance().apply { timeInMillis = millis }
        val year = calendar.get(Calendar.YEAR).coerceIn(1980, 2107)
        val time = (calendar.get(Calendar.HOUR_OF_DAY) shl 11) or
            (calendar.get(Calendar.MINUTE) shl 5) or (calendar.get(Calendar.SECOND) / 2)
        val date = ((year - 1980) shl 9) or ((calendar.get(Calendar.MONTH) + 1) shl 5) or
            calendar.get(Calendar.DAY_OF_MONTH)
        putShort(time.toShort())
        putShort(date.toShort())
    }
}
