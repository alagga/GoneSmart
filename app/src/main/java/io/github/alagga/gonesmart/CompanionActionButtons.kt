package io.github.alagga.gonesmart

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton

/** Canonical Home action and outline buttons, shared by companion screens. */
internal object CompanionActionButtons {
    private val COLOR_ACCENT = 0xFFA39AFF.toInt()
    fun primary(context: Context, text: String, onClick: () -> Unit): MaterialButton {
        fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
        return MaterialButton(context).apply {
            this.text = text
            textSize = 16f
            setTextColor(0xFF17151E.toInt())
            setTypeface(typeface, Typeface.BOLD)
            cornerRadius = dp(24)
            backgroundTintList = ColorStateList.valueOf(COLOR_ACCENT)
            insetTop = 0
            insetBottom = 0
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58))
        }
    }

    fun outline(context: Context, text: String, onClick: () -> Unit): MaterialButton {
        fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
        return MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.text = text
            textSize = 16f
            setTextColor(COLOR_ACCENT)
            strokeColor = ColorStateList.valueOf(0xFF5A5662.toInt())
            strokeWidth = dp(1)
            cornerRadius = dp(24)
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            insetTop = 0
            insetBottom = 0
            setOnClickListener { onClick() }
        }
    }
}
