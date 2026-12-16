/*
 * nc fork: installed apps shown as files (apps:// provider).
 */

package me.zhanghai.android.files.nc.apps

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    fun open(entries: List<Entry>): InputStream {
        if (size(entries) > MAX_32 || entries.size > 0xFFFF) {
            throw IOException("Too large for a ZIP file without ZIP64")
        }
        return ZipStream(entries)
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

        override fun read(): Int {
            val buffer = ByteArray(1)
            return if (read(buffer, 0, 1) < 0) -1 else buffer[0].toInt() and 0xFF
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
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
                header = centralDirectoryAndEnd()
                headerPosition = 0
                isFinished = true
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
                        throw java.io.InterruptedIOException()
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

        private fun centralDirectoryAndEnd(): ByteArray {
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
                putInt(offset.toInt())
                putShort(0) // comment
            }.array()
        }

        override fun close() {
            data?.close()
            data = null
        }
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
