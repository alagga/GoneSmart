package io.github.alagga.gonesmart

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Companion-only story UI. Never modifies GMMP's UI, queue, or library. */
class WrappedActivity : AppCompatActivity() {
    private data class Choice(val title: String, val period: WrappedPeriod?) {
        override fun toString() = title
    }

    private val bg = 0xFF151419.toInt()
    private val surface = 0xFF292533.toInt()
    private val accent = 0xFFA99BFF.toInt()
    private lateinit var summaryPanel: LinearLayout
    private lateinit var storyPreview: ImageView
    private var choices: List<Choice> = emptyList()
    private var chosen: WrappedPeriod? = null
    private var summary: WrappedSummary? = null
    private var previewBitmap: Bitmap? = null
    private var reloadAfterGmmp = false

    override fun onResume() {
        super.onResume()
        if (reloadAfterGmmp) {
            reloadAfterGmmp = false
            // GMMP may have created the very first snapshot while this
            // screen was away. Restore the real recap rather than leaving
            // users on the empty-state action.
            recreate()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(25), dp(22), dp(36))
        }
        scroll.addView(content)
        root.addView(scroll)
        setContentView(root)

        content.addView(text("GMMP Wrapped", 30f, true))
        content.addView(text("by GoneSmart", 16f, false, accent))
        gap(content, 16)
        content.addView(text(
            "Your music. Your moments. Your Wrapped.",
            14f, false, 0xFFCEC9D6.toInt()
        ))
        gap(content, 24)

        val loading = text("Loading local GMMP snapshots…", 15f)
        content.addView(loading)
        Thread({
            val store = WrappedSnapshotStore(applicationContext)
            val latest = store.latest()
            val monthly = store.monthly()
            if (latest == null) {
                // Do not depend on a future queue refill or Auto-DJ restart.
                // The live GMMP module listens for this targeted request.
                WrappedCaptureRequest.send(applicationContext)
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    content.removeView(loading)
                    populateWrapped(content, latest, monthly)
                }
            }
            if (latest == null) {
                // Observe for a bounded interval, not a permanent polling
                // service. A successful capture refreshes the actual story
                // without requiring the user to close and reopen GoneSmart.
                repeat(30) {
                    if (isFinishing || isDestroyed) return@Thread
                    Thread.sleep(1_000L)
                    if (store.latest() != null) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) recreate()
                        }
                        return@Thread
                    }
                }
            }
        }, "GoneSmart-Wrapped-Load").apply { isDaemon = true }.start()
    }

    private fun populateWrapped(
        content: LinearLayout,
        latest: WrappedSnapshot?,
        monthly: List<WrappedSnapshot>
    ) {
        if (latest == null || latest.tracks.isEmpty()) {
            content.addView(text("Your Wrapped is getting ready", 21f, true))
            gap(content, 10)
            content.addView(text(
                "Open GMMP to get started, then return here to discover " +
                    "your favorite tracks, artists and more.",
                16f
            ))
            gap(content, 20)
            content.addView(button("Check again") {
                recreate()
            })
            gap(content, 10)
            content.addView(button("Open GoneMAD Music Player") {
                val launch = packageManager.getLaunchIntentForPackage("gonemad.gmmp")
                if (launch == null) {
                    Toast.makeText(this, "GMMP is not installed", Toast.LENGTH_LONG).show()
                } else {
                    reloadAfterGmmp = true
                    startActivity(launch)
                }
            })
            return
        }

        val available = WrappedSnapshotPolicy.periods(monthly, latest)
        WrappedNoticeStore.markViewed(this)
        val byKey = available.associateBy { it.key }
        val now = YearMonth.now()
        val possible = mutableListOf(Choice("All time", byKey["all"]))
        val last = now.minusMonths(1)
        possible += Choice("Last month · $last", byKey["month:$last"])
        possible += Choice("This year · ${now.year}", byKey["year:${now.year}"])
        for (i in 1..12) {
            val month = now.minusMonths(i.toLong())
            possible += Choice("Month · $month", byKey["month:$month"])
        }
        for (year in now.year - 1 downTo now.year - 3) {
            possible += Choice("Year · $year", byKey["year:$year"])
        }
        available.filter { it.key.startsWith("span:") }
            .asReversed()
            .forEach { possible += Choice(it.label, it) }
        choices = possible.distinctBy { it.title }

        content.addView(text("LISTENING PERIOD", 13f, true, accent))
        gap(content, 8)
        val picker = Spinner(this).apply {
            background = rounded(surface, 18f)
            setPadding(dp(10), dp(7), dp(6), dp(7))
        }
        val adapter = object : ArrayAdapter<Choice>(
            this, android.R.layout.simple_spinner_dropdown_item, choices
        ) {
            override fun isEnabled(position: Int): Boolean = choices[position].period != null
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                (view as? TextView)?.setTextColor(Color.WHITE)
                return view
            }
            override fun getDropDownView(
                position: Int, convertView: View?, parent: ViewGroup
            ): View {
                val view = super.getDropDownView(position, convertView, parent)
                (view as? TextView)?.setTextColor(
                    if (isEnabled(position)) Color.WHITE else 0xFF85818E.toInt()
                )
                view.setBackgroundColor(0xFF282530.toInt())
                return view
            }
        }
        picker.adapter = adapter
        content.addView(picker, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(58)
        ))
        gap(content, 10)
        content.addView(text(
            "More months and years become available over time.",
            12f, false, 0xFFAAA5B6.toInt()
        ))
        gap(content, 22)

        storyPreview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(surface, 24f)
            clipToOutline = true
            setOnClickListener { openStory() }
        }
        content.addView(storyPreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(275)
        ))
        gap(content, 12)
        content.addView(button("View your story") { openStory() })
        gap(content, 22)
        summaryPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(summaryPanel)

        picker.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(
                parent: AdapterView<*>?, view: View?, position: Int, id: Long
            ) {
                val period = choices[position].period ?: return
                chosen = period
                summary = WrappedSnapshotPolicy.summarize(period)
                showSummary(period, summary!!)
            }
        }
    }

    private fun showSummary(period: WrappedPeriod, stats: WrappedSummary) {
        summaryPanel.removeAllViews()
        val previous = previewBitmap
        previewBitmap = WrappedStoryRenderer.render(period, stats, 0)
        storyPreview.setImageBitmap(previewBitmap)
        // Do not recycle bitmaps still referenced by the widget.
        previous?.let { /* eligible for GC after setImageBitmap */ }

        summaryPanel.addView(text("${stats.plays} plays", 30f, true))
        gap(summaryPanel, 7)
        summaryPanel.addView(text(
            if (period.start == null) "Your all-time music highlights"
            else "Your favorites for this period",
            14f
        ))
        gap(summaryPanel, 16)
        summaryPanel.addView(text("TOP SONGS", 16f, true, accent))
        rankRows(summaryPanel, stats.songs.map { "${it.title} — ${it.artist}" to it.count })
        gap(summaryPanel, 18)
        summaryPanel.addView(text("TOP ARTISTS", 16f, true, accent))
        rankRows(summaryPanel, stats.artists.map { it.name to it.count })
        gap(summaryPanel, 18)
        summaryPanel.addView(text("TOP ALBUMS", 16f, true, accent))
        rankRows(summaryPanel, stats.albums.map { it.name to it.count })
        gap(summaryPanel, 18)
        summaryPanel.addView(text("TOP GENRES", 16f, true, accent))
        rankRows(summaryPanel, stats.genres.map { it.name to it.count })
        gap(summaryPanel, 16)
        summaryPanel.addView(text(
            "Approx. ${stats.estimatedMinutes} minutes of music",
            13f
        ))
        if (stats.excludedUnmatchedTracks > 0) {
            gap(summaryPanel, 7)
            summaryPanel.addView(text(
                "Some tracks couldn't be included in this period.",
                12f
            ))
        }
        if (period.start != null && !period.calendarExact) {
            gap(summaryPanel, 8)
            summaryPanel.addView(text("Approximate period", 12f))
        }
    }

    private fun rankRows(parent: LinearLayout, values: List<Pair<String, Long>>) {
        if (values.isEmpty()) {
            parent.addView(text("No matching data.", 13f))
            return
        }
        values.take(5).forEachIndexed { index, row ->
            gap(parent, 8)
            parent.addView(text("${index + 1}. ${row.first} · ${row.second} plays", 15f))
        }
    }

    private fun openStory() {
        val period = chosen ?: return
        val stats = summary ?: return
        var page = 0
        var current: Bitmap? = null
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val canvas = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val picture = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        canvas.addView(picture, FrameLayout.LayoutParams(-1, -1))

        fun redraw() {
            val bitmap = WrappedStoryRenderer.render(period, stats, page)
            current = bitmap
            picture.setImageBitmap(bitmap)
            picture.alpha = 0.3f
            picture.animate().alpha(1f).setDuration(220L).start()
        }

        val taps = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val left = View(this).apply {
            setOnClickListener { page = (page - 1).coerceAtLeast(0); redraw() }
        }
        val right = View(this).apply {
            setOnClickListener { page = (page + 1).coerceAtMost(WrappedStoryRenderer.PAGE_COUNT - 1); redraw() }
        }
        taps.addView(left, LinearLayout.LayoutParams(0, -1, 1f))
        taps.addView(right, LinearLayout.LayoutParams(0, -1, 1f))
        canvas.addView(taps, FrameLayout.LayoutParams(-1, -1))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(15), dp(15), dp(15), dp(15))
            setBackgroundColor(0x88000000.toInt())
        }
        val close = button("Close") { dialog.dismiss() }
        controls.addView(close, LinearLayout.LayoutParams(0, dp(46), 1f))
        val share = button("Share") { shareCard(current) }
        val shareLayout = LinearLayout.LayoutParams(0, dp(46), 1f).apply {
            leftMargin = dp(8)
        }
        controls.addView(share, shareLayout)
        val instagram = button("IG Story") { shareCard(current, instagramStory = true) }
        controls.addView(instagram, LinearLayout.LayoutParams(0, dp(46), 1f).apply {
            leftMargin = dp(8)
        })
        canvas.addView(controls, FrameLayout.LayoutParams(
            -1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ))
        dialog.setContentView(canvas)
        dialog.show()
        dialog.window?.setLayout(-1, -1)
        redraw()
    }

    private fun shareCard(bitmap: Bitmap?, instagramStory: Boolean = false) {
        if (bitmap == null) return
        runCatching {
            val folder = File(cacheDir, "wrapped").apply { mkdirs() }
            val file = File(folder, "gmmp-wrapped-story.png")
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val uri = FileProvider.getUriForFile(
                this, "${BuildConfig.APPLICATION_ID}.diagnostic-files", file
            )
            if (instagramStory) {
                // Instagram's supported Sharing to Stories intent accepts a
                // content URI for the full-resolution background image.
                grantUriPermission(
                    "com.instagram.android", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                val story = Intent("com.instagram.share.ADD_TO_STORY").apply {
                    setDataAndType(uri, "image/png")
                    setPackage("com.instagram.android")
                    clipData = android.content.ClipData.newUri(
                        contentResolver, "GMMP Wrapped", uri
                    )
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(story)
            } else {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = android.content.ClipData.newUri(
                        contentResolver, "GMMP Wrapped", uri
                    )
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Share your GMMP Wrapped"))
            }
        }.onFailure {
            Toast.makeText(
                this,
                if (instagramStory) "Instagram Stories unavailable. Try Share instead."
                else "Unable to share the image",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun rounded(color: Int, radius: Float) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun button(label: String, click: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(0xFF514599.toInt(), 15f)
            setOnClickListener { click() }
        }

    private fun text(
        value: String, size: Float, bold: Boolean = false,
        color: Int = Color.WHITE
    ): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        setLineSpacing(dp(3).toFloat(), 1f)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun gap(layout: LinearLayout, height: Int) {
        layout.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()
}
