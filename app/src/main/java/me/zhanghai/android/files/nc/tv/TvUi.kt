/*
 * nc fork: what changes on a TV.
 */

package me.zhanghai.android.files.nc.tv

import android.content.Context
import android.content.DialogInterface
import android.content.res.Configuration
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible

object TvUi {
    /** Text is read from a sofa: this much larger than the user's own text size. */
    private const val FONT_SCALE = 1.25f

    /**
     * Checks configuration UI mode directly (zero Binder IPC; safe in [wrap] via applicationContext).
     */
    fun isTv(context: Context): Boolean =
        ((context.applicationContext ?: context).resources.configuration.uiMode and
            Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION

    /**
     * With a remote, a dialog opens with the focus on its message, where it shows nothing. Moves
     * it to the main button (positive, else neutral, else negative).
     */
    fun focusMainButton(dialog: AlertDialog) {
        listOf(
            DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL,
            DialogInterface.BUTTON_NEGATIVE
        ).firstNotNullOfOrNull { which ->
            dialog.getButton(which)?.takeIf { it.isVisible }
        }?.requestFocus()
    }

    /** [base] with larger text on a TV, otherwise [base] itself. */
    fun wrap(base: Context): Context {
        if (!isTv(base)) {
            return base
        }
        val configuration = Configuration(base.resources.configuration)
        configuration.fontScale *= FONT_SCALE
        return base.createConfigurationContext(configuration)
    }
}
