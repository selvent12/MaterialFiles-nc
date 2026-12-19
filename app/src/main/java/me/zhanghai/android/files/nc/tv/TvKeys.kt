/*
 * nc fork: remote-control keys on the files of a list (Android TV).
 */

package me.zhanghai.android.files.nc.tv

import android.view.KeyEvent
import android.view.Menu
import android.view.View
import android.widget.Checkable
import androidx.appcompat.widget.PopupMenu
import me.zhanghai.android.files.R

/**
 * Remote-control keys on a file in the list:
 * - Menu, or OK held down, opens the file's menu (the same one as its "⋮" button);
 * - that menu has "Select" / "Deselect", for selecting several files without touch.
 *
 * A short OK stays a normal click. Touch is not affected: a long touch still selects.
 */
object TvKeys {
    /** Call on the empty menu, before the file's own items, so that "Select" comes first. */
    fun addSelectItem(menu: Menu) {
        menu.add(Menu.NONE, R.id.nc_action_select, Menu.NONE, R.string.nc_tv_select)
    }

    fun initFileItem(itemView: View, iconLayout: View, menuButton: View) {
        if (TvUi.isTv(itemView.context)) {
            // One focus stop per file on TV. The icon (tap to select) has no focus highlight, so
            // the focus would seem lost on it, and from the "⋮" button Left jumps to odd places.
            // The row itself does both: Menu / OK held opens the menu, which has "Select".
            iconLayout.isFocusable = false
            menuButton.isFocusable = false
        }
    }

    fun bindFileItem(
        itemView: View,
        menuButton: View,
        popupMenu: PopupMenu,
        toggleSelection: () -> Unit
    ) {
        val selectItem = popupMenu.menu.findItem(R.id.nc_action_select) ?: return
        selectItem.setOnMenuItemClickListener {
            toggleSelection()
            true
        }
        val showMenu = {
            val checked = (itemView as? Checkable)?.isChecked == true
            selectItem.setTitle(if (checked) R.string.nc_tv_deselect else R.string.nc_tv_select)
            popupMenu.show()
        }
        menuButton.setOnClickListener { showMenu() }
        itemView.setOnKeyListener(OkAndMenuKeyListener(showMenu))
    }

    private class OkAndMenuKeyListener(private val showMenu: () -> Unit) : View.OnKeyListener {
        // The OK press being tracked, and whether it already opened the menu.
        private var okDown = false
        private var okLongPressed = false

        override fun onKey(view: View, keyCode: Int, event: KeyEvent): Boolean {
            if (!view.isEnabled) {
                return false
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    showMenu()
                }
                return true
            }
            if (!isOkKey(keyCode)) {
                return false
            }
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) {
                        okDown = true
                        okLongPressed = false
                        view.isPressed = true
                    } else if (okDown && !okLongPressed) {
                        // The key repeats once it has been held for the long-press time.
                        okLongPressed = true
                        view.isPressed = false
                        showMenu()
                    }
                }
                KeyEvent.ACTION_UP -> {
                    view.isPressed = false
                    if (okDown && !okLongPressed && !event.isCanceled) {
                        view.performClick()
                    }
                    okDown = false
                    okLongPressed = false
                }
            }
            return true
        }

        private fun isOkKey(keyCode: Int): Boolean =
            keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_BUTTON_A
    }
}
