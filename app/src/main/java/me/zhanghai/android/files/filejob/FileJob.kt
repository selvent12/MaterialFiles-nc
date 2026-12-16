/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import me.zhanghai.android.files.util.showToast
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Random

abstract class FileJob {
    val id = Random().nextInt()

    internal lateinit var service: FileJobService
        private set

    fun runOn(service: FileJobService) {
        this.service = service
        // nc: how the job ended, for the in-app progress and the "done" message
        var ncError: Throwable? = null
        try {
            run()
            // TODO: Toast
        } catch (e: InterruptedIOException) {
            ncError = e
            // TODO
            e.printStackTrace()
        } catch (e: Exception) {
            ncError = e
            e.printStackTrace()
            // nc: a job stopped by Cancel is not an error
            if (!me.zhanghai.android.files.nc.jobs.JobProgress.isCancellation(e)) {
                service.showToast(e.toString())
            }
        } finally {
            service.notificationManager.cancel(id)
            me.zhanghai.android.files.nc.jobs.JobProgress.finished(
                this, ncError, me.zhanghai.android.files.nc.jobs.JobProgress.isCancellation(ncError)
            )
        }
    }

    @Throws(IOException::class)
    protected abstract fun run()
}
