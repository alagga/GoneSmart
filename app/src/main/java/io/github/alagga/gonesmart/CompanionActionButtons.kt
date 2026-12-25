package io.github.alagga.gonesmart

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton

/** Single companion action/selector/tab style; no GMMP host resources. */
internal object CompanionActionButtons {
    private val ACCENT = 0xFFA39AFF.toInt()
    private val DARK_ACCENT = 0xFF34305F.toInt()
    private val TEXT = 0xFFF4F2F7.toInt()
    private val SECONDARY = 0xFFBEBAC5.toInt()
    private val SURFACE = 0xFF1E1D23.toInt()
    private val STROKE = 0xFF5A5662.toInt()
    private val RED = 0xFFFF5C68.toInt()
    const val HEIGHT_DP = 48
    const val GAP_DP = 8
    private fun dp(context: Context, n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()

    private fun base(context: Context, text: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.text = text
            isAllCaps = false
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            cornerRadius = dp(context, 18)
            insetTop = 0
            insetBottom = 0
            minimumHeight = dp(context, HEIGHT_DP)
            minHeight = dp(context, HEIGHT_DP)
            minimumWidth = 0
            minWidth = 0
            setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8))
            strokeWidth = dp(context, 1)
            strokeColor = ColorStateList.valueOf(STROKE)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    /** Decorative indicator for a single, fully clickable settings row. */
    fun chevron(context: Context) = android.widget.TextView(context).apply {
        text = "›"
        textSize = 26f
        setTextColor(SECONDARY)
        gravity = Gravity.CENTER
        minimumWidth = dp(context, 24)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun primary(context: Context, text: String, onClick: () -> Unit) =
        base(context, text, onClick).apply {
            backgroundTintList = ColorStateList.valueOf(ACCENT)
            setTextColor(0xFF17151E.toInt())
            strokeWidth = 0
        }
    fun outline(context: Context, text: String, onClick: () -> Unit) =
        base(context, text, onClick).apply {
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            setTextColor(ACCENT)
        }
    fun selector(context: Context, text: String, onClick: () -> Unit) =
        base(context, text, onClick).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            backgroundTintList = ColorStateList.valueOf(SURFACE)
            setTextColor(TEXT)
        }
    fun destructive(context: Context, text: String, onClick: () -> Unit) =
        outline(context, text, onClick).apply {
            setTextColor(RED)
            strokeColor = ColorStateList.valueOf(0xA6FF5C68.toInt())
        }
    // A compact visible chip inside a full-height touch target.
    fun category(context: Context, text: String, selected: Boolean, onClick: () -> Unit) =
        base(context, text, onClick).apply {
            insetTop = dp(context, 8)
            insetBottom = dp(context, 8)
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
            textSize = 13f
            cornerRadius = dp(context, 16)
            styleTab(this, selected)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    fun tab(context: Context, text: String, onClick: () -> Unit) =
        base(context, text, onClick).also { styleTab(it, false) }
    fun styleTab(button: MaterialButton, selected: Boolean) {
        button.backgroundTintList = ColorStateList.valueOf(if (selected) DARK_ACCENT else SURFACE)
        button.setTextColor(if (selected) TEXT else SECONDARY)
        button.strokeWidth = if (selected) 0 else dp(button.context, 1)
        button.isSelected = selected
    }
    fun row(context: Context, vararg buttons: MaterialButton): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            buttons.forEachIndexed { index, button ->
                addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) marginStart = dp(context, GAP_DP)
                })
            }
        }
}
