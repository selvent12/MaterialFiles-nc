/*
 * nc fork: PDF viewer. SPDX-License-Identifier: GPL-3.0-or-later
 */

package me.zhanghai.android.files.nc.pdf

import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.ext.SdkExtensions
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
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

    private var ncPdfView: PdfView? = null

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

    override fun onDestroyView() {
        ncPdfView = null
        super.onDestroyView()
    }

    /**
     * The search bar of AndroidX PDF lies over the bottom of the PDF, so focus search does not find
     * it below. Focuses its first button (Previous), found by place and not by the library's ids.
     */
    private fun focusSearchBar(pdfView: PdfView): Boolean {
        val pdfRect = Rect().also { pdfView.getGlobalVisibleRect(it) }
        val focusables = ArrayList<View>()
        pdfView.rootView.addFocusables(focusables, View.FOCUS_DOWN)
        val rect = Rect()
        return focusables.firstOrNull {
            it !== pdfView && it !is EditText && it.isShown &&
                it.getGlobalVisibleRect(rect) && Rect.intersects(rect, pdfRect)
        }?.requestFocus() == true
    }

    /**
     * Keys of a remote or a keyboard on the PDF. Up at the top of the document goes to [toolbar]
     * (AndroidX PDF keeps the focus, so search and the menu could not be reached). While the search
     * bar is open, Down goes to it (it sits below the PDF). Page keys, and channel keys where the
     * system passes them on, scroll by a screen; on a TV the arrows scroll by a quarter, since
     * AndroidX PDF moves only a few lines.
     */
    fun onKeyDown(event: KeyEvent, toolbar: View): Boolean {
        val pdfView = ncPdfView ?: return false
        if (!pdfView.isFocused || event.action != KeyEvent.ACTION_DOWN) {
            return false
        }
        val isTv = TvUi.isTv(pdfView.context)
        val page = pdfView.height * 9 / 10
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP ->
                if (pdfView.scrollY <= 0) {
                    toolbar.requestFocus()
                } else if (isTv) {
                    pdfView.scrollBy(0, -pdfView.height / 4)
                    true
                } else {
                    false
                }
            KeyEvent.KEYCODE_DPAD_DOWN ->
                if (isTextSearchActive) {
                    focusSearchBar(pdfView)
                } else if (isTv) {
                    pdfView.scrollBy(0, pdfView.height / 4)
                    true
                } else {
                    false
                }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                pdfView.scrollBy(0, -page)
                true
            }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                pdfView.scrollBy(0, page)
                true
            }
            else -> false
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

        ncPdfView = pdfView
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
