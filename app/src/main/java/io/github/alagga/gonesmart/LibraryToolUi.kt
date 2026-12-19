package io.github.alagga.gonesmart

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import androidx.appcompat.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.ScrollView
import android.widget.BaseAdapter
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.content.res.Configuration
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
    fun reviewLabel(symbol: String, label: String, color: Int, suffix: String = ""): CharSequence {
        val value = symbol + "  " + label + suffix
        return android.text.SpannableString(value).apply {
            setSpan(android.text.style.ForegroundColorSpan(color), 0, value.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    fun dp(n: Int) = (n * activity.resources.displayMetrics.density + .5f).toInt()
    fun rounded(color: Int, radius: Int = 16) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    fun root(title: String, onBack: () -> Unit = { activity.finish() }): LinearLayout {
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
                setNavigationOnClickListener { onBack() }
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
        setPadding(dp(24), dp(4), dp(24), dp(12))
        root.addView(this, LinearLayout.LayoutParams(-1, 0, 1f))
    }
    private var reviewBody: LinearLayout? = null
    private var reviewControls: ScrollView? = null
    private var reviewResults: ListView? = null

    /** Keep controls and list instances alive through rotation. Controls scroll
     * independently, and landscape uses a side-by-side layout. */
    fun attachReviewList(body: LinearLayout, results: ListView) {
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        while (body.childCount > 0) {
            val child = body.getChildAt(0)
            val params = child.layoutParams
            body.removeViewAt(0)
            content.addView(child, params)
        }
        val controls = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val landscape = false
                val height = View.MeasureSpec.getSize(heightMeasureSpec)
                val cap = if (!landscape && View.MeasureSpec.getMode(heightMeasureSpec) != View.MeasureSpec.UNSPECIFIED)
                    View.MeasureSpec.makeMeasureSpec((height * .60f).toInt(), View.MeasureSpec.AT_MOST)
                else heightMeasureSpec
                super.onMeasure(widthMeasureSpec, cap)
            }
        }.apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            addView(content, ViewGroup.LayoutParams(-1, -2))
        }
        reviewBody = body
        reviewControls = controls
        reviewResults = results
        body.addView(controls)
        body.addView(results)
        updateReviewLayout()
    }

    fun updateReviewLayout() {
        val body = reviewBody ?: return
        val controls = reviewControls ?: return
        val results = reviewResults ?: return
        val landscape = false // Companion screens deliberately portrait-only.
        body.orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        controls.layoutParams = if (landscape) LinearLayout.LayoutParams(0, -1, .42f).apply {
            marginEnd = dp(12)
        } else LinearLayout.LayoutParams(-1, -2)
        results.layoutParams = if (landscape) LinearLayout.LayoutParams(0, -1, .58f)
            else LinearLayout.LayoutParams(-1, 0, 1f)
        body.requestLayout()
    }

    fun text(value: String = "", size: Float = 14f, color: Int = SECONDARY, bold: Boolean = false) =
        TextView(activity).apply {
            text = value; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(4), dp(5), dp(4), dp(5))
        }
    fun button(label: String, primary: Boolean = false, action: () -> Unit): MaterialButton =
        (if (primary) CompanionActionButtons.primary(activity, label, action)
        else CompanionActionButtons.outline(activity, label, action)).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(4) }
        }
    fun buttonRow(vararg buttons: MaterialButton) =
        CompanionActionButtons.row(activity, *buttons).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(4) }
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
        // ListView's default rectangular selector conflicts with rounded rows.
        // Each row owns a shape-masked Material-style ripple instead.
        view.selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        view.setDrawSelectorOnTop(false)
    }

    // History is a single dialog surface. Preserve the theme's outside margins.
    fun showHistory(dialog: AlertDialog): AlertDialog {
        dialog.window?.let { window ->
            val bounds = android.graphics.Rect()
            window.decorView.background?.getPadding(bounds)
            window.setBackgroundDrawable(InsetDrawable(rounded(SURFACE),
                bounds.left, bounds.top, bounds.right, bounds.bottom))
        }
        dialog.show()
        dialog.listView?.apply {
            setBackgroundColor(SURFACE)
            selector = ColorDrawable(Color.TRANSPARENT)
            divider = InsetDrawable(ColorDrawable(0x24BEBAC5), dp(24), 0, dp(24), 0)
            dividerHeight = dp(1).coerceAtLeast(1)
        }
        return dialog
    }

    private fun rowBackground(selected: Boolean) = RippleDrawable(
        ColorStateList.valueOf(0x33A39AFF),
        rounded(if (selected) ACCENT_DARK else SURFACE),
        rounded(Color.WHITE)
    )
    private data class ReviewHolder(val row: LinearLayout, val label: TextView, val check: CheckBox)

    fun <T> rows(items: List<T>, selected: ((T) -> Boolean)? = null,
                 onSelection: ((T, Boolean) -> Unit)? = null,
                 canSelect: ((T) -> Boolean)? = null,
                 label: (T) -> CharSequence): BaseAdapter =
        rowAdapter(items, selected, onSelection, canSelect, false, label)

    fun <T> historyRows(items: List<T>, label: (T) -> CharSequence): BaseAdapter =
        rowAdapter(items, null, null, null, true, label)

    private fun <T> rowAdapter(items: List<T>, selected: ((T) -> Boolean)?,
                 onSelection: ((T, Boolean) -> Unit)?, canSelect: ((T) -> Boolean)?,
                 history: Boolean, label: (T) -> CharSequence): BaseAdapter =
        object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val h = (convertView?.tag as? ReviewHolder) ?: run {
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        if (history) {
                            setPadding(dp(24), dp(12), dp(18), dp(12))
                            minimumHeight = dp(48)
                            background = RippleDrawable(ColorStateList.valueOf(0x33A39AFF),
                                ColorDrawable(SURFACE), ColorDrawable(Color.WHITE))
                        } else setPadding(dp(14), dp(12), dp(8), dp(12))
                    }
                    val labelView = TextView(activity).apply {
                        setTextColor(TEXT); textSize = 14f
                        setLineSpacing(dp(3).toFloat(), 1f)
                    }
                    val check = CheckBox(activity).apply {
                        buttonTintList = ColorStateList.valueOf(ACCENT)
                        isFocusable = false
                        isFocusableInTouchMode = false
                        contentDescription = "Select track for review"
                    }
                    row.addView(labelView, LinearLayout.LayoutParams(0, -2, 1f))
                    row.addView(check, LinearLayout.LayoutParams(dp(48), dp(48)))
                    if (history) row.addView(TextView(activity).apply {
                        text = "›"
                        textSize = 22f
                        setTextColor(ACCENT)
                        setPadding(dp(10), 0, 0, 0)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                    ReviewHolder(row, labelView, check).also { row.tag = it }
                }
                val item = items[position]
                h.label.text = label(item)
                if (history) {
                    h.check.visibility = View.GONE
                    return h.row
                }
                h.check.setOnCheckedChangeListener(null)
                h.check.visibility = if (selected == null || canSelect?.invoke(item)==false) View.GONE else View.VISIBLE
                h.check.isChecked = selected?.invoke(item) == true
                h.row.background = rowBackground(h.check.isChecked)
                h.check.setOnCheckedChangeListener { _, checked ->
                    onSelection?.invoke(item, checked)
                    h.row.background = rowBackground(checked)
                }
                return h.row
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
