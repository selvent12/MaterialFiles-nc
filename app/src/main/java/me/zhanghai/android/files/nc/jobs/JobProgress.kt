/*
 * nc fork: progress of copy / move / delete inside the app (not only in a notification).
 */

package me.zhanghai.android.files.nc.jobs

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.filejob.FileJob
import me.zhanghai.android.files.filelist.name
import me.zhanghai.android.files.navigation.NavigationRootMapLiveData
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedByInterruptException

/** What a running file job shows: the same title, text and progress as its notification. */
data class JobState(
    val id: Int,
    val title: CharSequence,
    val text: CharSequence?,
    val max: Int,
    val progress: Int,
    val indeterminate: Boolean,
    val cancelable: Boolean
)

/**
 * Hooks:
 * - `FileJob.postNotification()` (FileJobs.kt) calls [publish] with what it puts in the
 *   notification, so the dual-pane screen can show it too (Android TV hides notifications, and
 *   they need a permission on Android 13+);
 * - `FileJob.runOn()` calls [finished] when the job ends;
 * - `FileJobService.copy/move/delete` call [describe], so the end of the job can be announced
 *   ("Copy done: 5 items → Download").
 */
object JobProgress {
    enum class Kind { COPY, MOVE, DELETE, SEND, RECEIVE }

    private class Description(
        val kind: Kind,
        val count: Int,
        val target: Path?,
        val targetName: String? = null
    )

    private val lock = Any()
    private val states = LinkedHashMap<Int, JobState>()
    private val descriptions = mutableMapOf<Int, Description>()

    private val _liveData = MutableLiveData<List<JobState>>(emptyList())
    val liveData: LiveData<List<JobState>>
        get() = _liveData

    private val mainHandler = Handler(Looper.getMainLooper())

    fun <J : FileJob> describe(
        job: J,
        kind: Kind,
        count: Int,
        target: Path?,
        targetName: String? = null
    ): J {
        synchronized(lock) { descriptions[job.id] = Description(kind, count, target, targetName) }
        return job
    }

    fun publish(
        job: FileJob,
        title: CharSequence,
        text: CharSequence?,
        max: Int,
        progress: Int,
        indeterminate: Boolean,
        cancelable: Boolean
    ) {
        synchronized(lock) {
            states[job.id] = JobState(
                job.id, title, text, max, progress, indeterminate, cancelable
            )
            _liveData.postValue(states.values.toList())
        }
    }

    fun discard(id: Int) {
        synchronized(lock) {
            descriptions.remove(id)
            if (states.remove(id) != null) {
                _liveData.postValue(states.values.toList())
            }
        }
    }

    /**
     * Whether [throwable] means the job was stopped by Cancel. Cancel interrupts the job's thread,
     * which shows up as an [InterruptedIOException], or as a [ClosedByInterruptException] when it
     * happens inside a channel transfer, possibly wrapped by the file system.
     */
    fun isCancellation(throwable: Throwable?, isJobCancelled: Boolean = false): Boolean {
        if (isJobCancelled) {
            return true
        }
        throwable ?: return false
        val causes = generateSequence(throwable) { it.cause }.take(16).toList()
        if (causes.any { it is SocketTimeoutException }) {
            return false
        }
        if (Thread.currentThread().isInterrupted) {
            return true
        }
        return causes.any {
            it is InterruptedIOException || it is ClosedByInterruptException ||
                it is InterruptedException
        }
    }

    /**
     * @param error null if the job ended normally
     * @param cancelled the job was cancelled by the user
     */
    fun finished(job: FileJob, error: Throwable?, cancelled: Boolean) {
        val description: Description?
        synchronized(lock) {
            states.remove(job.id)
            description = descriptions.remove(job.id)
            _liveData.postValue(states.values.toList())
        }
        description ?: return
        // An error already has its own message (from the job itself).
        if (error != null && !cancelled) {
            return
        }
        mainHandler.post {
            val context = application
            Toast.makeText(context, message(context, description, cancelled), Toast.LENGTH_LONG)
                .show()
        }
    }

    private fun message(context: Context, description: Description, cancelled: Boolean): String {
        val count = description.count
        val target = description.targetName ?: description.target?.let { path ->
            NavigationRootMapLiveData.value?.get(path)?.getName(context) ?: path.name
        }
        val res = when (description.kind) {
            Kind.COPY -> if (cancelled) R.plurals.nc_job_copy_cancelled_format
                else R.plurals.nc_job_copy_done_format
            Kind.MOVE -> if (cancelled) R.plurals.nc_job_move_cancelled_format
                else R.plurals.nc_job_move_done_format
            Kind.DELETE -> if (cancelled) R.plurals.nc_job_delete_cancelled_format
                else R.plurals.nc_job_delete_done_format
            Kind.SEND -> if (cancelled) R.plurals.nc_job_send_cancelled_format
                else R.plurals.nc_job_send_done_format
            Kind.RECEIVE -> if (cancelled) R.plurals.nc_job_receive_cancelled_format
                else R.plurals.nc_job_receive_done_format
        }
        return context.resources.getQuantityString(res, count, count, target ?: "")
    }
}
