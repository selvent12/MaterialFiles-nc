package me.zhanghai.android.files.nc.usb

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.file.asDocumentTreeUriOrNull
import me.zhanghai.android.files.nc.dualpane.DualPaneActivity
import me.zhanghai.android.files.provider.document.createDocumentTreeRootPath
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe

class OpenDocumentRootActivity : AppActivity() {
    private val args by args<Args>()

    private val openDocumentTreeLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(), ::onOpenDocumentTreeResult
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        UsbDocumentRoot.resolvePathImmediately(args.rootUri)?.let {
            deliverPath(it)
            return
        }
        if (savedInstanceState == null) {
            try {
                openDocumentTreeLauncher.launch(
                    UsbDocumentRoot.buildOpenDocumentTreeIntent(args.rootUri)
                )
            } catch (e: ActivityNotFoundException) {
                showToast(R.string.activity_not_found)
                finish()
            }
        }
    }

    private fun onOpenDocumentTreeResult(result: ActivityResult) {
        if (result.resultCode == RESULT_OK) {
            val treeUri = result.data?.data?.asDocumentTreeUriOrNull()
            if (treeUri != null) {
                UsbDocumentRoot.persistAndRegisterTreeUri(treeUri, args.rootUri)
                deliverPath(treeUri.value.createDocumentTreeRootPath())
                return
            }
        }
        finish()
    }

    private fun deliverPath(path: Path) {
        if (args.openInFileList) {
            startActivitySafe(DualPaneActivity.createViewIntent(path))
        } else {
            setResult(RESULT_OK, Intent().apply { extraPath = path })
        }
        finish()
    }

    @Parcelize
    class Args(val rootUri: Uri, val openInFileList: Boolean) : ParcelableArgs

    companion object {
        fun createIntent(rootUri: Uri, openInFileList: Boolean): Intent =
            OpenDocumentRootActivity::class.createIntent()
                .putArgs(Args(rootUri, openInFileList))
    }
}
