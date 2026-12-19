package io.github.alagga.gonesmart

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
            divider = InsetDrawable(ColorDrawable(0x24BEBAC5), ui.dp(24), 0, ui.dp(24), 0)
            dividerHeight = ui.dp(1).coerceAtLeast(1)
        }
        return dialog
    }
}
