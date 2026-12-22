/*
 * nc fork: PDF viewer. SPDX-License-Identifier: GPL-3.0-or-later
 */

package me.zhanghai.android.files.nc.pdf

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import androidx.annotation.RequiresApi
import androidx.fragment.app.commitNow
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.NcPdfViewerActivityBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.nc.tv.TvUi
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser

/**
 * Shows a PDF with AndroidX PDF, which renders it in an isolated process. AndroidX PDF requires
 * API 28, so the manifest disables this activity on older versions (nc_pdf_viewer_enabled) and
 * PDFs open in another app there.
 *
 * No internet: the rendering process has no permissions, AndroidX PDF has no network code
 * (tools/audit-telemetry.sh --deps checks it), and links are not opened. A PDF on a server of the
 * local network is read by the file provider of NC, like any other file.
 *
 * To update AndroidX PDF, see docs/androidx-pdf/SYNC_PLAYBOOK.md.
 */
@RequiresApi(Build.VERSION_CODES.P)
class PdfViewerActivity : AppActivity() {
    private lateinit var binding: NcPdfViewerActivityBinding
    private lateinit var uri: Uri

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(TvUi.wrap(newBase))
    }

    /**
     * Without a text classifier, Android does not analyze the selected text to offer a browser or
     * other apps for it.
     */
    override fun getSystemService(name: String): Any? =
        if (name == Context.TEXT_CLASSIFICATION_SERVICE) null else super.getSystemService(name)

    /**
     * AndroidX PDF needs Material 3 attributes, which the Material 2 theme of the app lacks. Not
     * forced, so these only fill in what the current theme does not define.
     */
    override fun onApplyThemeResource(theme: Resources.Theme, resid: Int, first: Boolean) {
        super.onApplyThemeResource(theme, resid, first)

        theme.applyStyle(R.style.ThemeOverlay_MaterialFiles_NcPdf, false)
        theme.applyStyle(
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar, false
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val uri = intent.data
        if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT) {
            finish()
            return
        }
        this.uri = uri

        binding = NcPdfViewerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)

        if (savedInstanceState == null) {
            val fragment = NcPdfViewerFragment()
            supportFragmentManager.commitNow { add(R.id.fragmentContainer, fragment) }
            fragment.documentUri = uri
        }
        lifecycleScope.launch {
            title = withContext(Dispatchers.IO) { getDisplayName(uri) }
                ?: getString(R.string.nc_pdf_viewer_title)
        }
    }

    private fun getDisplayName(uri: Uri): String? =
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (e: Exception) {
            // The provider belongs to another app, and may throw anything.
            e.printStackTrace()
            null
        }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        fragment?.onKeyDown(event, binding.toolbar) == true || super.dispatchKeyEvent(event)

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.nc_pdf_viewer, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.nc_pdf_action_search).isVisible = fragment?.canSearch == true
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.nc_pdf_action_search -> {
                fragment?.let { it.isTextSearchActive = !it.isTextSearchActive }
                true
            }
            R.id.nc_pdf_action_share -> {
                startActivitySafe(uri.createSendStreamIntent(MimeType.PDF).withChooser())
                true
            }
            R.id.nc_pdf_action_open_with -> {
                openWith()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun openWith() {
        val intent = uri.createViewIntent(MimeType.PDF).withChooser().putExtra(
            Intent.EXTRA_EXCLUDE_COMPONENTS,
            arrayOf(ComponentName(this, PdfViewerActivity::class.java))
        )
        startActivitySafe(intent)
    }

    private val fragment: NcPdfViewerFragment?
        get() =
            supportFragmentManager.findFragmentById(R.id.fragmentContainer) as NcPdfViewerFragment?
}
