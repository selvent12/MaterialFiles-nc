/*
 * nc fork: PDF viewer. SPDX-License-Identifier: GPL-3.0-or-later
 */

package me.zhanghai.android.files.nc.pdf

import android.os.Build
import android.os.Bundle
import android.os.ext.SdkExtensions
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresApi
import androidx.pdf.ExperimentalPdfApi
import androidx.pdf.PdfDocument
import androidx.pdf.content.ExternalLink
import androidx.pdf.selection.ContextMenuComponent
import androidx.pdf.selection.PdfSelectionMenuKeys
import androidx.pdf.view.PdfView
import androidx.pdf.viewer.fragment.PdfViewerFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.nc.tv.TvUi
import me.zhanghai.android.files.util.copyText

/** The only class that extends AndroidX PDF; uses only its public API, to make updates easy. */
@RequiresApi(Build.VERSION_CODES.P)
class NcPdfViewerFragment : PdfViewerFragment() {
    /** False until the document is loaded, and always where the system cannot search a PDF. */
    var canSearch = false
        private set

    /** Back closes the search bar first. */
    private val closeSearchCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            isTextSearchActive = false
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        requireActivity().onBackPressedDispatcher
            .addCallback(viewLifecycleOwner, closeSearchCallback)
        // The search bar also has its own close button, without a public callback; showing or hiding
        // it causes a layout. The callback must not stay enabled, or Android would not show the
        // predictive back animation.
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            closeSearchCallback.isEnabled = isTextSearchActive
        }
    }

    override fun onLoadDocumentSuccess(document: PdfDocument) {
        super.onLoadDocumentSuccess(document)

        canSearch = isSearchSupported()
        requireActivity().invalidateOptionsMenu()
    }

    override fun onLoadDocumentError(error: Throwable) {
        super.onLoadDocumentError(error)

        error.printStackTrace()
        canSearch = false
        requireActivity().invalidateOptionsMenu()
    }

    /** Not calling super, which shows the button for annotating the PDF in another app. */
    override fun onRequestImmersiveMode(enterImmersive: Boolean) {
        isToolboxVisible = false
    }

    /** The PDF viewer never leads to the internet: a link is not opened, only shown and copied. */
    override fun onLinkClicked(externalLink: ExternalLink): Boolean {
        val link = externalLink.uri.toString()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.nc_pdf_link_title)
            .setMessage(link)
            .setPositiveButton(R.string.nc_pdf_link_copy) { _, _ ->
                clipboardManager.copyText(link, requireContext())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .also { TvUi.focusMainButton(it) }
        return true
    }

    /**
     * Keeps only the menu items that stay inside the viewer. The others ("smart actions") open the
     * selected address in a browser or in another app.
     */
    @OptIn(ExperimentalPdfApi::class)
    override fun onPdfViewCreated(pdfView: PdfView) {
        super.onPdfViewCreated(pdfView)

        pdfView.addSelectionMenuItemPreparer(object : PdfView.SelectionMenuItemPreparer {
            override fun onPrepareSelectionMenuItems(components: MutableList<ContextMenuComponent>) {
                components.removeAll { it.key !in ALLOWED_SELECTION_MENU_KEYS }
            }
        })
    }

    // Copies the condition of AndroidX PDF (isRequiredSdkExtensionAvailable(13) for PdfFeature.SEARCH),
    // which is not public API. To check at each update: docs/androidx-pdf/SYNC_PLAYBOOK.md.
    private fun isSearchSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13

    companion object {
        private val ALLOWED_SELECTION_MENU_KEYS = setOf(
            PdfSelectionMenuKeys.CopyKey, PdfSelectionMenuKeys.CopyLinkKey,
            PdfSelectionMenuKeys.GoToKey, PdfSelectionMenuKeys.SelectAllKey
        )
    }
}
