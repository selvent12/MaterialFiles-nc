/*
 * nc fork: progress of the running copy / move / delete jobs, at the bottom of the dual-pane screen.
 */

package me.zhanghai.android.files.nc.dualpane

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filejob.FileJobReceiver
import me.zhanghai.android.files.nc.jobs.JobState
import me.zhanghai.android.files.util.getColorByAttr

/**
 * One row per running job: its title and details (as in the notification), a progress bar and a
 * Cancel button that can be reached with a TV remote. Rows are updated in place so that the focus
 * stays on a Cancel button while the progress changes. Hidden when nothing runs.
 */
internal class JobProgressBand(context: Context) : LinearLayout(context) {
    private val rows = LinkedHashMap<Int, Row>()

    /** Called when the band is shown or hidden (the panes then give it the bottom inset). */
    var onVisibilityChanged: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(
            MaterialColors.getColor(
                context,
                com.google.android.material.R.attr.colorSurfaceContainer,
                context.getColorByAttr(R.attr.colorAppBarSurface)
            )
        )
        visibility = GONE
    }

    fun update(states: List<JobState>) {
        val ids = states.map { it.id }.toSet()
        rows.keys.filter { it !in ids }.forEach { id -> removeView(rows.remove(id)) }
        for (state in states) {
            val row = rows.getOrPut(state.id) {
                Row(context, state.id).also {
                    addView(
                        it, LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    )
                }
            }
            row.bind(state)
        }
        val newVisibility = if (states.isEmpty()) GONE else VISIBLE
        if (visibility != newVisibility) {
            visibility = newVisibility
            onVisibilityChanged?.invoke()
        }
    }

    private class Row(context: Context, private val jobId: Int) : LinearLayout(context) {
        private val titleView = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface))
        }

        private val textView = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            alpha = 0.7f
        }

        private val progressBar =
            ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)

        private val cancelButton = MaterialButton(
            context, null, androidx.appcompat.R.attr.borderlessButtonStyle
        ).apply {
            setText(android.R.string.cancel)
            setOnClickListener {
                context.sendBroadcast(FileJobReceiver.createIntent(jobId))
            }
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val density = resources.displayMetrics.density
            setPadding((16 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), 0)
            val column = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(titleView)
                addView(textView)
                addView(
                    progressBar, LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            addView(column, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(cancelButton)
        }

        fun bind(state: JobState) {
            setTextIfChanged(titleView, state.title.toString())
            val text = state.text?.toString().orEmpty()
            setTextIfChanged(textView, text)
            textView.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            progressBar.isIndeterminate = state.indeterminate || state.max <= 0
            if (!progressBar.isIndeterminate) {
                progressBar.max = state.max
                progressBar.progress = state.progress
            }
            cancelButton.visibility = if (state.cancelable) View.VISIBLE else View.GONE
        }

        private fun setTextIfChanged(view: TextView, text: String) {
            if (view.text.toString() != text) {
                view.text = text
            }
        }
    }
}
