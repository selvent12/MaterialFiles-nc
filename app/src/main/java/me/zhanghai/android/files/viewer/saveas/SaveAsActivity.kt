/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.saveas

import android.os.Bundle
import android.os.Environment
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeTypeOrNull
import me.zhanghai.android.files.file.isInAppPrivateDir
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.nc.usb.OpenDocumentRootActivity
import me.zhanghai.android.files.nc.usb.UsbDocumentRoot
import me.zhanghai.android.files.util.saveAsPath
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe

class SaveAsActivity : AppActivity() {
    private val createFileLauncher =
        registerForActivityResult(FileListActivity.CreateFileContract(), ::onCreateFileResult)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val intent = intent
        if (UsbDocumentRoot.isDocumentRootIntent(intent)) {
            intent.data?.let {
                startActivitySafe(OpenDocumentRootActivity.createIntent(it, openInFileList = true))
            }
            finish()
            return
        }
        val mimeType = intent.type?.asMimeTypeOrNull() ?: MimeType.ANY
        val path = intent.saveAsPath
        val title = path?.fileName?.toString()
        if (path == null || title == null || path.isInAppPrivateDir()) {
            showToast(R.string.save_as_error)
            finish()
            return
        }
        val initialPath =
            Paths.get(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path
            )
        createFileLauncher.launch(Triple(mimeType, title, initialPath))
    }

    private fun onCreateFileResult(result: Path?) {
        if (result == null) {
            finish()
            return
        }
        val sourcePath = intent.saveAsPath
        if (sourcePath == null || sourcePath.isInAppPrivateDir()) {
            showToast(R.string.save_as_error)
            finish()
            return
        }
        FileJobService.save(sourcePath, result, this)
        finish()
    }
}
