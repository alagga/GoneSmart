package io.github.alagga.gonesmart

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckedTextView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator

/** Shared companion library-tool styling, matching AudioProfilesActivity. */
internal class LibraryToolUi(private val activity: AppCompatActivity) {
    companion object {
        val BG = 0xFF151419.toInt()
        val SURFACE = 0xFF1E1D23.toInt()
        val TEXT = 0xFFF4F2F7.toInt()
        val SECONDARY = 0xFFBEBAC5.toInt()
        val ACCENT = 0xFFA39AFF.toInt()
        val ACCENT_DARK = 0xFF34305F.toInt()
    }
    fun dp(n: Int) = (n * activity.resources.displayMetrics.density + .5f).toInt()
    fun rounded(color: Int, radius: Int = 16) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    fun root(title: String): LinearLayout {
        activity.supportActionBar?.hide()
        activity.window.statusBarColor = BG
        activity.window.navigationBarColor = BG
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            addView(MaterialToolbar(activity).apply {
                this.title = title
                setTitleTextColor(TEXT)
                setBackgroundColor(BG)
                navigationIcon = AppCompatResources.getDrawable(activity, R.drawable.ic_arrow_back_24)
                navigationIcon?.setTint(TEXT)
                navigationContentDescription = "Back"
                setNavigationOnClickListener { activity.finish() }
                menu.add("Open GMMP").apply { setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_NEVER) }
                setOnMenuItemClickListener {
                    val launch = activity.packageManager.getLaunchIntentForPackage("gonemad.gmmp")
                    if (launch != null) activity.startActivity(launch)
                    else android.widget.Toast.makeText(activity, "GMMP is not installed.", android.widget.Toast.LENGTH_LONG).show()
                    true
                }
            }, LinearLayout.LayoutParams(-1, dp(64)))
        }
    }
    fun body(root: LinearLayout): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(22), dp(4), dp(22), dp(12))
        root.addView(this, LinearLayout.LayoutParams(-1, 0, 1f))
    }
    fun text(value: String = "", size: Float = 14f, color: Int = SECONDARY, bold: Boolean = false) =
        TextView(activity).apply {
            text = value; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(4), dp(5), dp(4), dp(5))
        }
    fun button(label: String, primary: Boolean = false, action: () -> Unit) =
        MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label; isAllCaps = false; textSize = 13f
            setTextColor(if (primary) ACCENT else TEXT)
            backgroundTintList = ColorStateList.valueOf(if (primary) ACCENT_DARK else SURFACE)
            strokeColor = ColorStateList.valueOf(if (primary) ACCENT else 0xFF5A5662.toInt())
            strokeWidth = dp(1); cornerRadius = dp(16)
            minimumHeight = dp(44); insetTop = dp(3); insetBottom = dp(3)
            setOnClickListener { action() }
        }
    fun progress() = LinearProgressIndicator(activity).apply {
        setIndicatorColor(ACCENT)
        trackColor = ACCENT_DARK
        trackThickness = dp(4)
        trackCornerRadius = dp(2)
        isIndeterminate = true
        visibility = View.GONE
    }
    fun progress(bar: LinearProgressIndicator, done: Int, total: Int) {
        val indeterminate = total <= 0
        // Material disallows switching a visible determinate bar back to
        // indeterminate (e.g. library received -> finding import cohort).
        if (bar.isIndeterminate != indeterminate) {
            bar.visibility = View.INVISIBLE
            bar.isIndeterminate = indeterminate
        }
        if (!indeterminate) {
            bar.max = total
            bar.setProgressCompat(done.coerceIn(0, total), false)
        }
        bar.visibility = View.VISIBLE
    }
    fun list(view: ListView) {
        view.setBackgroundColor(BG)
        view.divider = android.graphics.drawable.ColorDrawable(BG)
        view.dividerHeight = dp(8)
        view.setPadding(0, dp(8), 0, dp(8))
        view.clipToPadding = false
    }
    fun rows(labels: List<String>, checked: Boolean = false): ArrayAdapter<String> =
        object : ArrayAdapter<String>(activity, if (checked) android.R.layout.simple_list_item_multiple_choice
            else android.R.layout.simple_list_item_1, labels) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(TEXT)
                v.textSize = 14f
                v.setLineSpacing(dp(3).toFloat(), 1f)
                v.setPadding(dp(14), dp(12), dp(14), dp(12))
                v.background = rounded(SURFACE)
                if (v is CheckedTextView) v.checkMarkTintList = ColorStateList.valueOf(ACCENT)
                return v
            }
        }
    fun choices(labels: List<String>) = object : ArrayAdapter<String>(activity, android.R.layout.simple_spinner_item, labels) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            (super.getView(position, convertView, parent) as TextView).apply {
                setTextColor(TEXT); textSize = 14f; setPadding(dp(12), dp(10), dp(12), dp(10))
            }
        override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
            (super.getDropDownView(position, convertView, parent) as TextView).apply {
                setTextColor(TEXT); setBackgroundColor(SURFACE); setPadding(dp(16), dp(12), dp(16), dp(12))
            }
    }.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
}
