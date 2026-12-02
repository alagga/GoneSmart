package io.github.alagga.gonesmart

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.ContentValues
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import com.google.android.material.appbar.MaterialToolbar
import kotlin.random.Random
import androidx.core.content.FileProvider
import java.io.File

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
    private val designPrefs by lazy {
        getSharedPreferences("gonesmart_wrapped_design", MODE_PRIVATE)
    }
    private var selectedDesign = WrappedVisualStyle.VIBRANT
    private var selectedParodyTagline: String? = null
    private var showSummaryGenre = true
    private val designSwatches = linkedMapOf<WrappedVisualStyle, TextView>()
    private lateinit var designOptions: LinearLayout
    private lateinit var standardTab: TextView
    private lateinit var parodyTab: TextView
    private var designCategory = WrappedVisualStyle.Category.STANDARD
    private var legacyImageToSave: Bitmap? = null
    private val legacySaveRequest = 7109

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
        selectedDesign = runCatching {
            WrappedVisualStyle.valueOf(
                designPrefs.getString("design", WrappedVisualStyle.VIBRANT.name)
                    ?: WrappedVisualStyle.VIBRANT.name
            )
        }.getOrDefault(WrappedVisualStyle.VIBRANT)
        designCategory = selectedDesign.category
        showSummaryGenre = designPrefs.getBoolean("summary_genre", true)
        selectedParodyTagline = if (
            selectedDesign.category == WrappedVisualStyle.Category.PARODY
        ) {
            designPrefs.getString("parody_tagline", null)
                ?.takeIf { it in WrappedVisualStyle.parodyTaglines }
                ?: pickNewParodyTagline()
        } else null
        supportActionBar?.hide()
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        // Match the native companion navigation in AudioProfilesActivity:
        // a proper MaterialToolbar with the same back arrow and finish action.
        val toolbar = MaterialToolbar(this).apply {
            setBackgroundColor(bg)
            title = "GMMP Wrapped"
            setTitleTextColor(Color.WHITE)
            navigationIcon = AppCompatResources.getDrawable(
                this@WrappedActivity, R.drawable.ic_arrow_back_24
            )
            navigationIcon?.setTint(Color.WHITE)
            navigationContentDescription = "Back"
            setNavigationOnClickListener { finish() }
        }
        root.addView(toolbar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(64)
        ))
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(25), dp(22), dp(36))
        }
        scroll.addView(content)
        root.addView(scroll)
        setContentView(root)

        content.addView(text("by GoneSmart", 16f, false, accent))
        gap(content, 16)
        content.addView(text(
            "Your music. Your moments. Your Wrapped.",
            14f, false, 0xFFCEC9D6.toInt()
        ))
        gap(content, 24)

        val loading = text("Preparing your Wrapped…", 15f)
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

        val available = WrappedSnapshotPolicy.selectablePeriods(
            WrappedSnapshotPolicy.periods(monthly, latest)
        )
        WrappedNoticeStore.markViewed(this)
        val allTime = available.firstOrNull { it.key == "all" }
        val months = available.filter { it.key.startsWith("month:") }
            .sortedByDescending { it.key }
        val years = available.filter { it.key.startsWith("year:") }
            .sortedByDescending { it.key }
        // Only present periods that can actually be played back.
        // Do not fill the dropdown with unavailable greyed-out years/months.
        choices = buildList {
            allTime?.let { add(Choice("All time", it)) }
            months.forEach { add(Choice(WrappedStoryRenderer.displayPeriod(it), it)) }
            years.forEach { add(Choice(WrappedStoryRenderer.displayPeriod(it), it)) }
        }.distinctBy { it.period?.key }

        content.addView(text("LISTENING PERIOD", 13f, true, accent))
        gap(content, 8)
        val picker = Spinner(this).apply {
            background = rounded(surface, 18f)
            setPadding(dp(10), dp(7), dp(6), dp(7))
        }
        val adapter = object : ArrayAdapter<Choice>(
            this, android.R.layout.simple_spinner_dropdown_item, choices
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                (view as? TextView)?.setTextColor(Color.WHITE)
                return view
            }
            override fun getDropDownView(
                position: Int, convertView: View?, parent: ViewGroup
            ): View {
                val view = super.getDropDownView(position, convertView, parent)
                (view as? TextView)?.setTextColor(Color.WHITE)
                view.setBackgroundColor(0xFF282530.toInt())
                return view
            }
        }
        picker.adapter = adapter
        if (choices.size > 1) {
            content.addView(picker, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58)
            ))
        } else {
            content.addView(text("All time", 18f, true).apply {
                setPadding(dp(12), dp(14), dp(12), dp(14))
                background = rounded(surface, 18f)
            })
        }
        gap(content, 22)
        content.addView(text("CHOOSE YOUR DESIGN", 13f, true, accent))
        gap(content, 10)
        addDesignPicker(content)
        gap(content, 22)

        storyPreview = ImageView(this).apply {
            // The setup page shows a compact teaser, not a second full story.
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(surface, 24f)
            clipToOutline = true
            contentDescription = "Top 5 Wrapped preview. Tap to view the full card."
            setOnClickListener { openStory(startAtSummary = true) }
        }
        content.addView(storyPreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(275)
        ))
        gap(content, 8)
        content.addView(text(
            "Your Top 5 at a glance. In the story, tap the genre tile to hide or show it.",
            12f, false, 0xFFCEC9D6.toInt()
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
                val period = choices.getOrNull(position)?.period ?: return
                selectPeriod(period, userSelected = true)
            }
        }
        // The only period available after the first snapshot is All time.
        // With only one choice, Spinner is intentionally NOT added to the
        // view hierarchy, so its selection listener will never fire.
        // Select explicitly after all dependent views are initialized.
        WrappedSnapshotPolicy.initialPeriod(choices.mapNotNull { it.period })
            ?.let(::selectPeriod)
    }

    private fun selectPeriod(period: WrappedPeriod, userSelected: Boolean = false) {
        // Avoid recomputing an 18k+ track summary when Android delivers the
        // initial Spinner selection event after explicit initialization.
        if (chosen?.key == period.key && summary != null) return
        chosen = period
        summary = WrappedSnapshotPolicy.summarize(period)
        showSummary(period, summary!!)
        // Never show a warning for the programmatic All time default or a
        // restoration event. Only an actual incomplete user selection warns.
        if (userSelected) showIncompletePeriodWarning(period)
    }

    private fun showIncompletePeriodWarning(period: WrappedPeriod) {
        val periodName = WrappedStoryRenderer.displayPeriod(period)
            .removeSuffix(" (incomplete)")
        val message = WrappedSnapshotPolicy.incompleteWarningMessage(period, periodName)
            ?: return
        AlertDialog.Builder(this)
            .setTitle("Incomplete listening period")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }
    private fun showSummary(period: WrappedPeriod, stats: WrappedSummary) {
        summaryPanel.removeAllViews()
        val previous = previewBitmap
        previewBitmap = WrappedStoryRenderer.render(
            period, stats, WrappedStoryRenderer.SUMMARY_PAGE,
            selectedDesign, selectedParodyTagline, showSummaryGenre
        )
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
            summaryPanel.addView(text(
                if (period.incomplete) "Incomplete period" else "Approximate period",
                12f
            ))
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

    private fun openStory(startAtSummary: Boolean = false) {
        val period = chosen ?: return
        val stats = summary ?: return
        var pages = WrappedStoryRenderer.visiblePages(showSummaryGenre)
        var pageIndex = if (startAtSummary) {
            pages.indexOf(WrappedStoryRenderer.SUMMARY_PAGE).coerceAtLeast(0)
        } else 0
        var animator: ValueAnimator? = null
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)

        // The entire viewer uses the chosen visual theme. Its action rows are
        // inside the immersive window but *outside* the fitted 9:16 artwork;
        // exported PNGs therefore never contain system controls or overlays.
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(selectedDesign.first, selectedDesign.second)
            )
        }
        val progress = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(13), dp(12), dp(13), dp(10))
            gravity = Gravity.CENTER_VERTICAL
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(30)))

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
        }
        val close = button("Close") { dialog.dismiss() }
        val save = button("Save") {
            // Complete the visible reveal before opening external UI.
            // A paused half-revealed card would otherwise hide Next forever.
            animator?.end()
            saveCard(
                WrappedStoryRenderer.render(
                    period, stats, pages[pageIndex],
                    selectedDesign, selectedParodyTagline, showSummaryGenre
                ), period, pages[pageIndex]
            )
        }
        header.addView(close, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        header.addView(save, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        val stage = FrameLayout(this)
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        val picture = object : View(this) {
            var reveal = 0f
            override fun onDraw(canvas: android.graphics.Canvas) {
                super.onDraw(canvas)
                if (width <= 0 || height <= 0) return
                val scale = kotlin.math.min(width / 1080f, height / 1920f)
                canvas.save()
                canvas.translate(
                    (width - 1080f * scale) / 2f,
                    (height - 1920f * scale) / 2f
                )
                canvas.scale(scale, scale)
                WrappedStoryRenderer.draw(
                    canvas, period, stats, pages[pageIndex],
                    selectedDesign, selectedParodyTagline, showSummaryGenre, reveal
                )
                canvas.restore()
            }
        }
        stage.addView(picture, FrameLayout.LayoutParams(-1, -1))

        val fills = mutableListOf<View>()
        fun rebuildProgress() {
            fills.clear()
            progress.removeAllViews()
            pages.forEachIndexed { index, _ ->
                val track = FrameLayout(this).apply {
                    setBackgroundColor(0x55000000)
                }
                val fill = View(this).apply {
                    setBackgroundColor(Color.WHITE)
                    pivotX = 0f
                    scaleX = 0f
                }
                track.addView(fill, FrameLayout.LayoutParams(-1, -1))
                progress.addView(track, LinearLayout.LayoutParams(
                    0, dp(4), 1f
                ).apply { if (index > 0) marginStart = dp(4) })
                fills.add(fill)
            }
        }
        rebuildProgress()
        fun updateProgress(fraction: Float) {
            fills.forEachIndexed { index, bar ->
                bar.scaleX = when {
                    index < pageIndex -> 1f
                    index == pageIndex -> fraction
                    else -> 0f
                }
            }
        }

        lateinit var genreHint: Button
        lateinit var next: Button
        fun renderPage(direction: Int = 1) {
            animator?.cancel()
            picture.animate().cancel()
            val page = pages[pageIndex]
            genreHint.visibility = if (page == WrappedStoryRenderer.SUMMARY_PAGE) {
                View.VISIBLE
            } else View.GONE
            genreHint.text = if (showSummaryGenre) "Hide genre" else "Show genre"
            next.visibility = View.INVISIBLE
            next.text = if (pageIndex == pages.lastIndex) "Done" else "Next ›"
            next.contentDescription = if (pageIndex == pages.lastIndex) {
                "Finish the Wrapped story"
            } else {
                "Continue to the next Wrapped story card"
            }
            picture.reveal = 0f
            picture.invalidate()
            picture.alpha = 0.18f
            picture.translationX = (if (direction < 0) -dp(35) else dp(35)).toFloat()
            picture.animate().alpha(1f).translationX(0f)
                .setDuration(390L).start()
            updateProgress(0f)
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = WrappedStoryRenderer.pageDurationMs(page)
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener {
                    val fraction = it.animatedValue as Float
                    picture.reveal = fraction
                    picture.invalidate()
                    updateProgress(fraction)
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) {
                        cancelled = true
                    }
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (cancelled || !dialog.isShowing) return
                        // No auto-advance. The finished page stays on screen
                        // until Next, a horizontal swipe, or a side tap.
                        picture.reveal = 1f
                        picture.invalidate()
                        updateProgress(1f)
                        next.visibility = View.VISIBLE
                        next.animate().cancel()
                        next.alpha = 0f
                        next.animate().alpha(1f).setDuration(240L).start()
                    }
                })
                start()
            }
        }
        fun navigate(offset: Int) {
            val position = WrappedStoryRenderer.navigateIndex(pageIndex, pages, offset)
            if (position == pageIndex) return
            pageIndex = position
            renderPage(if (offset < 0) -1 else 1)
        }

        genreHint = button("Hide genre") {
            showSummaryGenre = !showSummaryGenre
            designPrefs.edit().putBoolean("summary_genre", showSummaryGenre).apply()
            pages = WrappedStoryRenderer.visiblePages(showSummaryGenre)
            pageIndex = pages.indexOf(WrappedStoryRenderer.SUMMARY_PAGE)
            rebuildProgress()
            showSummary(period, stats)
            renderPage()
        }.apply {
            visibility = View.GONE
            contentDescription = "Show or hide Top Genre in your Wrapped summary image"
        }
        root.addView(genreHint, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = dp(14)
            marginEnd = dp(14)
            topMargin = dp(3)
            bottomMargin = dp(3)
        })

        var downX = 0f
        var downY = 0f
        var downAt = 0L
        val gesture = View(this).apply {
            isClickable = true
            contentDescription = "Wrapped story. Swipe left for next, swipe right " +
                "for previous, or use the Next button when the animation finishes."
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        downY = event.y
                        downAt = android.os.SystemClock.uptimeMillis()
                        animator?.pause()
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val dx = event.x - downX
                        val dy = event.y - downY
                        val swipe = kotlin.math.abs(dx) > dp(54) &&
                            kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.2f
                        when {
                            swipe -> navigate(if (dx < 0f) 1 else -1)
                            android.os.SystemClock.uptimeMillis() - downAt > 450L ->
                                animator?.resume()
                            kotlin.math.abs(dy) > dp(45) -> animator?.resume()
                            else -> {
                                val scale = kotlin.math.min(
                                    view.width / 1080f, view.height / 1920f
                                )
                                val xImage = (event.x -
                                    (view.width - 1080f * scale) / 2f) / scale
                                val yImage = (event.y -
                                    (view.height - 1920f * scale) / 2f) / scale
                                if (pages[pageIndex] == WrappedStoryRenderer.SUMMARY_PAGE &&
                                    showSummaryGenre && xImage in 55f..1020f &&
                                    yImage in 1530f..1795f
                                ) {
                                    genreHint.performClick()
                                } else if (event.x < view.width * 0.30f) {
                                    navigate(-1)
                                } else {
                                    navigate(1)
                                }
                            }
                        }
                        view.performClick()
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        animator?.resume()
                        true
                    }
                    else -> true
                }
            }
        }
        stage.addView(gesture, FrameLayout.LayoutParams(-1, -1))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(12))
        }
        val share = button("Share this card") {
            animator?.end()
            shareCard(WrappedStoryRenderer.render(
                period, stats, pages[pageIndex],
                selectedDesign, selectedParodyTagline, showSummaryGenre
            ))
        }
        share.contentDescription =
            "Share the current Wrapped story card as a photo"
        next = button("Next ›") {
            if (pageIndex == pages.lastIndex) dialog.dismiss() else navigate(1)
        }.apply { visibility = View.INVISIBLE }
        controls.addView(share, LinearLayout.LayoutParams(0, -2, 2f))
        controls.addView(next, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = dp(8)
        })
        root.addView(controls, LinearLayout.LayoutParams(-1, -2))

        dialog.setOnDismissListener {
            animator?.cancel()
            picture.animate().cancel()
            next.animate().cancel()
        }
        dialog.setContentView(root)
        dialog.show()
        dialog.window?.apply {
            setLayout(-1, -1)
            // Treat Wrapped like a real fullscreen story, including on the
            // Android 13 device used for companion testing.
            decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
        }
        renderPage()
    }

    private fun shareCard(bitmap: Bitmap?) {
        if (bitmap == null) return
        Thread({
            runCatching {
                val folder = File(cacheDir, "wrapped").apply { mkdirs() }
                val file = File(folder, "gmmp-wrapped-${System.currentTimeMillis()}.png")
                file.outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                val uri = FileProvider.getUriForFile(
                    this, "${BuildConfig.APPLICATION_ID}.diagnostic-files", file
                )
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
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
                runOnUiThread {
                    Toast.makeText(this, "Unable to share the image", Toast.LENGTH_LONG).show()
                }
            }
        }, "GoneSmart-Wrapped-Share").start()
    }

    private fun saveCard(bitmap: Bitmap?, period: WrappedPeriod, page: Int) {
        if (bitmap == null) return
        val filename = "GMMP_Wrapped_${period.key.replace(Regex("[^a-zA-Z0-9_-]"), "_")}" +
            "_${page + 1}_${System.currentTimeMillis()}.png"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            legacyImageToSave = bitmap
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/png"
                putExtra(Intent.EXTRA_TITLE, filename)
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, legacySaveRequest)
            return
        }

        // Android 10+: no storage permission or file-system path required.
        // The image is visible to Gallery and under Pictures/GoneSmart Wrapped.
        Thread({
            var uri: Uri? = null
            val result = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/GoneSmart Wrapped"
                    )
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val collection = MediaStore.Images.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY
                )
                uri = contentResolver.insert(collection, values)
                    ?: error("Cannot create photo in Pictures")
                contentResolver.openOutputStream(uri!!)?.use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                } ?: error("Cannot open destination photo")
                contentResolver.update(
                    uri!!,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null, null
                )
                true
            }.onFailure {
                uri?.let { failedUri ->
                    runCatching { contentResolver.delete(failedUri, null, null) }
                }
            }.getOrDefault(false)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this,
                        if (result) "Saved to Pictures / GoneSmart Wrapped"
                        else "Couldn't save the image",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }, "GoneSmart-Wrapped-Save").start()
    }

    @Deprecated("Legacy Android document save callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != legacySaveRequest) return
        val image = legacyImageToSave
        legacyImageToSave = null
        val target = data?.data
        if (resultCode != RESULT_OK || target == null || image == null) return
        Thread({
            val saved = runCatching {
                contentResolver.openOutputStream(target)?.use {
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                } ?: error("Cannot open document")
                true
            }.getOrDefault(false)
            runOnUiThread {
                Toast.makeText(this,
                    if (saved) "Image saved" else "Couldn't save the image",
                    Toast.LENGTH_LONG
                ).show()
            }
        }, "GoneSmart-Wrapped-LegacySave").start()
    }

    private fun addDesignPicker(content: LinearLayout) {
        // Two real design tabs, not a horizontal strip of seven tiny labels.
        // The chosen style remains persistent and is reused for preview,
        // full-screen cards, sharing and saving.
        val categories = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fun categoryTab(
            label: String, category: WrappedVisualStyle.Category
        ) = text(label, 15f, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(13), dp(8), dp(13))
            setOnClickListener {
                designCategory = category
                showDesignCategory()
            }
        }
        standardTab = categoryTab("Standard", WrappedVisualStyle.Category.STANDARD)
        parodyTab = categoryTab("Parody", WrappedVisualStyle.Category.PARODY)
        categories.addView(standardTab, LinearLayout.LayoutParams(0, dp(48), 1f))
        categories.addView(parodyTab, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            leftMargin = dp(8)
        })
        content.addView(categories)
        gap(content, 9)

        designOptions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        content.addView(designOptions)
        showDesignCategory()
    }

    private fun showDesignCategory() {
        if (!::designOptions.isInitialized) return
        standardTab.background = rounded(
            if (designCategory == WrappedVisualStyle.Category.STANDARD)
                accent else surface, 14f
        )
        parodyTab.background = rounded(
            if (designCategory == WrappedVisualStyle.Category.PARODY)
                accent else surface, 14f
        )
        standardTab.setTextColor(
            if (designCategory == WrappedVisualStyle.Category.STANDARD) bg else Color.WHITE
        )
        parodyTab.setTextColor(
            if (designCategory == WrappedVisualStyle.Category.PARODY) bg else Color.WHITE
        )
        designSwatches.clear()
        designOptions.removeAllViews()
        val designs = WrappedVisualStyle.inCategory(designCategory)
        if (designCategory == WrappedVisualStyle.Category.PARODY) {
            designOptions.addView(text(
                "A playful nod to streaming – made for your own music.",
                12f, color = 0xFFCEC9D6.toInt()
            ))
            gap(designOptions, 10)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        designs.forEachIndexed { index, design ->
            val swatch = text(design.label, 12f, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(3), dp(13), dp(3), dp(13))
                setOnClickListener {
                    // Selecting a parody again also draws a fresh tagline.
                    // Switching the category alone does not reroll it.
                    selectedDesign = design
                    selectedParodyTagline = if (
                        design.category == WrappedVisualStyle.Category.PARODY
                    ) pickNewParodyTagline() else null
                    designPrefs.edit().putString("design", design.name).apply()
                    refreshDesignPicker()
                    val period = chosen
                    val stats = summary
                    if (period != null && stats != null) showSummary(period, stats)
                }
            }
            designSwatches[design] = swatch
            row.addView(swatch, LinearLayout.LayoutParams(0, dp(64), 1f).apply {
                if (index != 0) leftMargin = dp(6)
            })
        }
        designOptions.addView(row)
        refreshDesignPicker()
    }

    private fun pickNewParodyTagline(): String {
        val selected = WrappedVisualStyle.chooseTagline(
            Random.nextInt(WrappedVisualStyle.parodyTaglines.size)
        )
        designPrefs.edit().putString("parody_tagline", selected).apply()
        return selected
    }

    private fun refreshDesignPicker() {
        designSwatches.forEach { (design, view) ->
            view.background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(design.first, design.second)
            ).apply {
                cornerRadius = dp(15f).toFloat()
                setStroke(if (design == selectedDesign) dp(3) else dp(1),
                    if (design == selectedDesign) Color.WHITE else 0x55FFFFFF)
            }
            view.alpha = if (design == selectedDesign) 1f else 0.90f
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
