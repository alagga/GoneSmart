package io.github.alagga.gonesmart

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** App-owned alerts only. Never apply the companion palette to GMMP windows. */
internal class CompanionDialogBuilder(private val owner: AppCompatActivity) : AlertDialog.Builder(owner) {
    override fun create(): AlertDialog {
        val dialog = super.create()
        val ui = LibraryToolUi(owner)
        dialog.window?.let { window ->
            val bounds = Rect()
            window.decorView.background?.getPadding(bounds)
            window.setBackgroundDrawable(InsetDrawable(ui.rounded(LibraryToolUi.SURFACE),
                bounds.left, bounds.top, bounds.right, bounds.bottom))
        }
        // AppCompat has created the list by this point. Preserve caller listeners,
        // checked states, focus and the default selector for native choice rows.
        dialog.listView?.apply {
            setBackgroundColor(LibraryToolUi.SURFACE)
            val rows = this
            val inset = ui.dp(24)
            divider = object : InsetDrawable(ColorDrawable(0x24BEBAC5), inset, 0, inset, 0) {
                override fun draw(canvas: Canvas) {
                    // ListView can also request a divider in its bottom padding or
                    // during overscroll. Only paint gaps bounded by attached rows.
                    val first = rows.getChildAt(0) ?: return
                    val last = rows.getChildAt(rows.childCount - 1) ?: return
                    if (isDialogRowGap(bounds.top, bounds.bottom, first.bottom, last.top)) {
                        super.draw(canvas)
                    }
                }
            }
            dividerHeight = ui.dp(1).coerceAtLeast(1)
        }
        return dialog
    }
}

internal fun isDialogRowGap(top: Int, bottom: Int, firstRowBottom: Int, lastRowTop: Int): Boolean =
    top >= firstRowBottom && bottom > top && bottom <= lastRowTop
