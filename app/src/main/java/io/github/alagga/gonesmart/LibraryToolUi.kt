package io.github.alagga.gonesmart

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.progressindicator.LinearProgressIndicator

/** Shared companion library-tool styling, matching AudioProfilesActivity. */
internal class LibraryToolUi(private val activity: AppCompatActivity) {
    companion object {
        val BG = 0xFF151419.toInt()
        val SURFACE = 0xFF1E1D23.toInt()
        val TEXT = 0xFFF4F2F7.toInt()
        val ACCENT = 0xFFA39AFF.toInt()
        val ACCENT_DARK = 0xFF34305F.toInt()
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
    fun progress() = LinearProgressIndicator(activity).apply {
        setIndicatorColor(ACCENT)
        trackColor = ACCENT_DARK
        trackThickness = dp(4)
        trackCornerRadius = dp(2)
        isIndeterminate = true
        visibility = View.GONE
    }
}
