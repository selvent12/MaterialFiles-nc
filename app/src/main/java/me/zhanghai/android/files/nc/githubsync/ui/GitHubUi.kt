/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.ui

import android.app.Activity
import android.os.Environment
import android.widget.AutoCompleteTextView
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.ui.UnfilteredArrayAdapter
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI

internal object GitHubUi {
    /** `Download/GitHub/<repository>`: a folder of its own, since asset names often repeat. */
    @Suppress("DEPRECATION")
    fun defaultDestinationUri(repoName: String?): String {
        val downloads =
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val folder = File(downloads, "GitHub")
        return Paths.get((repoName?.let { File(folder, it) } ?: folder).path).toUri().toString()
    }

    fun displayPath(uri: String): String =
        try {
            Paths.get(URI.create(uri)).toUserFriendlyString()
        } catch (_: RuntimeException) {
            uri
        }
}

/** A drop-down of fixed choices; [selectedIndex] survives a configuration change by its text. */
internal class ChoiceField(
    activity: Activity,
    private val view: AutoCompleteTextView,
    private val choices: List<String>,
    onChanged: () -> Unit = {}
) {
    init {
        view.setAdapter(
            UnfilteredArrayAdapter(activity, R.layout.dropdown_item, objects = choices)
        )
        view.setOnItemClickListener { _, _, _, _ -> onChanged() }
    }

    var selectedIndex: Int
        get() = choices.indexOf(view.text.toString()).coerceAtLeast(0)
        set(value) = view.setText(choices[value], false)
}

@Throws(IOException::class)
internal fun InputStream.readBytesAtMost(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val count = read(buffer)
        if (count < 0) return output.toByteArray()
        output.write(buffer, 0, count)
        if (output.size() > limit) throw IOException("File too large")
    }
}
