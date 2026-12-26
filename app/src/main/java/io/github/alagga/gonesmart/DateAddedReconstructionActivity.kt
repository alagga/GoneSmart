package io.github.alagga.gonesmart

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import com.google.android.material.appbar.MaterialToolbar
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Explicit, read-only chronology preview. No database or file mutation. */
class DateAddedReconstructionActivity : AppCompatActivity() {
    private lateinit var panel:LibraryPanel
    private val resumeState get()=getSharedPreferences("library-resume",MODE_PRIVATE)
    private val permission=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
    private val worker = Executors.newSingleThreadExecutor()
    private var task: Future<*>? = null
    private var generation = 0
    private var selectedBatches = emptyList<DateAddedReconstruction.Batch>()
    private var library = emptyList<TagAuditTrack>()
    private var detection: DateAddedReconstruction.Detection? = null
    private var chosenStarts = emptySet<Long>()
    private lateinit var chooseBatches: Button
    private var proposals = emptyList<DateAddedReconstruction.Proposal>()
    private lateinit var cancel: Button
    private lateinit var progress: com.google.android.material.progressindicator.LinearProgressIndicator
    private val skin by lazy { LibraryToolUi(this) }
    private val zone = ZoneId.systemDefault()
    private lateinit var status: TextView
    private lateinit var scan: Button
    private lateinit var personal: RadioButton
    private lateinit var release: RadioButton
    private lateinit var fallback: CheckBox
    private lateinit var list: ListView
    private lateinit var toolbar: MaterialToolbar
    private lateinit var setup: android.widget.ScrollView
    private lateinit var results: LinearLayout
    private lateinit var openResults: Button
    private lateinit var resultSummary: TextView
    private lateinit var filter: Button
    private var filterIndex = 0
    private var shown = emptyList<DateAddedReconstruction.Proposal>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screen = skin.root("Date Added Reconstruction") { navigateBack() }
        val body = skin.body(screen)
        toolbar = screen.getChildAt(0) as MaterialToolbar
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setup = android.widget.ScrollView(this).apply { addView(root); isFillViewport = false }
        body.addView(setup, LinearLayout.LayoutParams(-1, -1))
        toolbar.menu.add("Export review report").setOnMenuItemClickListener {
            if (proposals.isEmpty() || task != null)
                android.widget.Toast.makeText(this, "Complete a preview first.", android.widget.Toast.LENGTH_SHORT).show()
            else exportReview()
            true
        }
        root.addView(skin.text("Review automatically detected mass imports, earliest first. Select only groups from your original import. No dates are changed."))
        val radioColors = android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(LibraryToolUi.ACCENT, LibraryToolUi.SECONDARY))
        personal = RadioButton(this).apply {
            text = "Personal Date Added"; id = android.view.View.generateViewId()
            setTextColor(LibraryToolUi.TEXT); buttonTintList = radioColors
        }
        release = RadioButton(this).apply {
            text = "Release Chronology"; id = android.view.View.generateViewId()
            setTextColor(LibraryToolUi.TEXT); buttonTintList = radioColors
        }
        val modes = RadioGroup(this).apply {
            background = skin.rounded(LibraryToolUi.SURFACE)
            setPadding(skin.dp(10), skin.dp(6), skin.dp(10), skin.dp(6))
            addView(personal); addView(release); check(personal.id)
        }
        root.addView(modes)
        fallback = CheckBox(this).apply {
            text = "Fall back to plausible release year"; isChecked = true
            setTextColor(LibraryToolUi.SECONDARY); buttonTintList = radioColors
        }
        root.addView(fallback)
        scan = skin.button("Find import batches", primary = true) { startScan() }
        root.addView(scan)
        chooseBatches = skin.button("Choose import batches") { showBatches() }.apply {
            visibility = android.view.View.GONE
        }
        root.addView(chooseBatches)
        cancel = skin.button("Cancel") { panel.job?.command("Cancel") ?: cancelWork() }.apply { visibility = android.view.View.GONE }
        val pause=skin.button("Pause") {}
        root.addView(pause)
        root.addView(cancel)
        panel=LibraryPanel(this,pause,cancel)
        status = skin.text("Ready to scan", 14f, LibraryToolUi.TEXT, true)
        root.addView(status)
        progress = skin.progress()
        root.addView(progress)
        openResults = skin.button("Open results", primary = true) { showResults() }.apply {
            visibility = android.view.View.GONE
        }
        root.addView(openResults)
        root.addView(skin.text("Personal estimates use available evidence. Old release years outside the observed library chronology are not used as personal fallback."))
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        resultSummary = skin.text(size = 13f)
        results.addView(resultSummary)
        filter = CompanionActionButtons.selector(this, "All results") {
            val counts = filterCounts()
            val labels = Array<CharSequence>(4) { i -> styledFilter(i, " (" + counts[i] + ")") }
            CompanionDialogBuilder(this).setTitle("Filter results")
                .setSingleChoiceItems(labels, filterIndex) { dialog, index ->
                    dialog.dismiss(); filterIndex = index; renderResults()
                }.setNegativeButton("Cancel", null).show()
        }
        results.addView(filter)
        list = ListView(this).also(skin::list).apply {
            setOnItemClickListener { _, _, position, _ ->
                shown.getOrNull(position)?.let(::showProposal)
            }
        }
        results.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(results, LinearLayout.LayoutParams(-1, -1))
        results.visibility = android.view.View.GONE
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = navigateBack()
        })
        modes.setOnCheckedChangeListener { _, _ -> fallback.isEnabled = personal.isChecked; preview() }
        fallback.setOnCheckedChangeListener { _, _ -> preview() }
        setContentView(screen)
        if(resumeState.getBoolean("date",false) && LibraryOperation.jobs.isEmpty()) startScan()
    }

    private fun navigateBack() {
        if(panel.job!=null) { moveTaskToBack(true); return }
        if (results.visibility == android.view.View.VISIBLE) {
            showSetup()
        } else if (task != null) {
            CompanionDialogBuilder(this).setTitle("Cancel scan?")
                .setNegativeButton("Keep checking", null)
                .setPositiveButton("Leave") { _, _ -> cancelWork(); finish() }.show()
        } else finish()
    }
    private fun showSetup() {
        results.visibility = android.view.View.GONE
        setup.visibility = android.view.View.VISIBLE
        toolbar.title = "Date Added Reconstruction"
    }
    private fun showResults() {
        if (proposals.isEmpty()) return
        setup.visibility = android.view.View.GONE
        results.visibility = android.view.View.VISIBLE
        toolbar.title = "Date Added review"
        renderResults()
    }
    private fun yearEstimate(row: DateAddedReconstruction.Proposal) =
        row.date != null && row.source.contains("year", ignoreCase = true)
    private val filterLabels = arrayOf("All results", "Date evidence", "Year estimates", "Unresolved")
    private val filterSymbols = arrayOf("≡", "✓", "!", "?")
    private val filterColors = intArrayOf(LibraryToolUi.ACCENT, 0xFF4CC96A.toInt(), 0xFFFFC857.toInt(), 0xFFFF5C68.toInt())
    private fun styledFilter(index: Int, suffix: String = "") =
        skin.reviewLabel(filterSymbols[index], filterLabels[index], filterColors[index], suffix)
    private fun filterCounts(): IntArray = intArrayOf(proposals.size,
        proposals.count { it.date != null && !yearEstimate(it) },
        proposals.count(::yearEstimate), proposals.count { it.date == null })
    private fun renderResults() {
        val dated = proposals.count { it.date != null && !yearEstimate(it) }
        val years = proposals.count(::yearEstimate)
        val unresolved = proposals.count { it.date == null }
        val counts = intArrayOf(proposals.size, dated, years, unresolved)
        resultSummary.text = proposals.size.toString() + " tracks · " + dated + " date evidence · " +
            years + " year estimates · " + unresolved + " unresolved"
        filter.text = styledFilter(filterIndex, " (" + counts[filterIndex] + ")  ▾")
        shown = proposals.filter { row -> when (filterIndex) {
            1 -> row.date != null && !yearEstimate(row)
            2 -> yearEstimate(row)
            3 -> row.date == null
            else -> true
        } }
        list.adapter = skin.rows(shown) { row ->
            val text = android.text.SpannableStringBuilder()
            text.append(row.track.artist + " — " + row.track.title + "\n")
            val start = text.length
            text.append(if (row.date == null) "? Unresolved" else if (yearEstimate(row)) "! Year estimate" else "✓ Date evidence")
            text.setSpan(android.text.style.ForegroundColorSpan(
                filterColors[if (row.date == null) 3 else if (yearEstimate(row)) 2 else 1]),
                start, text.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.append("\n" + date(row.track.dateAdded!!) + " → " + (row.date?.let(::date) ?: "Unchanged") + "\n" + row.source)
            text
        }
    }

    private fun date(value: Long) = Instant.ofEpochMilli(value).atZone(zone).toLocalDate().toString()

    private fun startScan() {
        if(panel.job!=null) return
        if(android.os.Build.VERSION.SDK_INT>=33 && !LibraryOperation.notificationsAllowed(this))
            permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        resumeState.edit().putBoolean("date",true).apply()
        showSetup()
        val token = ++generation
        task?.cancel(true)
        selectedBatches = emptyList()
        library = emptyList()
        detection = null
        chosenStarts = emptySet()
        proposals = emptyList()
        chooseBatches.visibility = android.view.View.GONE
        list.adapter = null
        scan.isEnabled = false
        setBusy(true)
        val op=panel.begin("Date Added · Find imports") { cancelWork() }
        status.text = "Reading current GMMP library and available file timestamps…"
        task = worker.submit {
            val result = runCatching {
                val tracks = TagAuditLiveLibrary.request(applicationContext, chronology = true) { label, done, total ->
                    op.progress("Reading GMMP",done,total)
                    runOnUiThread {
                        if (token == generation && !isDestroyed && !isFinishing) {
                            status.text = label; skin.progress(progress, done, total)
                        }
                    }
                }
                op.await()
                op.progress("Detecting imports",0,0)
                runOnUiThread { if (token == generation && !isDestroyed) {
                    status.text = "Detecting mass imports…"; skin.progress(progress, 0, 0)
                } }
                tracks to DateAddedReconstruction.detect(tracks, System.currentTimeMillis()).also { op.await() }
            }
            runOnUiThread {
                if (token != generation || isDestroyed || isFinishing) return@runOnUiThread
                task = null
                scan.isEnabled = true
                setBusy(false)
                resumeState.edit().remove("date").apply()
                panel.end(if(result.isSuccess) "Import check complete" else "Scan failed")
                result.onSuccess { (tracks, detection) ->
                    if (detection == null) status.text = "No sufficiently supported initial import candidate."
                    else {
                        library = tracks
                        this@DateAddedReconstructionActivity.detection = detection
                        chosenStarts = setOf(detection.batch.start)
                        chooseBatches.visibility = android.view.View.VISIBLE
                        chooseBatches.text = "Choose import batches (" + detection.candidates.size + ")"
                        status.text = detection.candidates.size.toString() + " detected mass imports · minimum " +
                            detection.minimumTracks + " tracks"
                        android.util.Log.i("GoneSmart", "DateAdded | candidate sizes=" +
                            detection.candidates.map { it.tracks.size } + " | earlier excluded=" + detection.earlierTracks +
                            " | minimum=" + detection.minimumTracks + " | earliest=" + detection.batch.start + " | largest=" + detection.largestCandidate.start)
                        showBatches()
                    }
                }.onFailure { status.text = it.message ?: "Library scan failed." }
            }
        }
    }

    private fun dateTime(value: Long) = Instant.ofEpochMilli(value).atZone(zone)
        .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

    private fun showBatches() {
        val current = detection ?: return
        if (task != null) return
        val groups = current.candidates
        val checked = groups.map { it.start in chosenStarts }.toBooleanArray()
        val labels = groups.map { group ->
            dateTime(group.start) + " – " + dateTime(group.end) + "\n" +
                group.tracks.size + " tracks" +
                (if (group.start == current.batch.start) " · earliest candidate" else "") +
                (if (group.start == current.largestCandidate.start) " · largest batch" else "")
        }
        CompanionDialogBuilder(this)
            .setTitle("Detected mass imports · earliest first")
            .setMultiChoiceItems(labels.toTypedArray(), checked) { _, i, selected -> checked[i] = selected }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Preview selected") { _, _ ->
                val starts = groups.filterIndexed { i, _ -> checked[i] }.map { it.start }.toSet()
                val selected = DateAddedReconstruction.select(current, starts)
                if (selected.isEmpty()) {
                    android.widget.Toast.makeText(this, "Select at least one detected batch.", android.widget.Toast.LENGTH_LONG).show()
                } else {
                    chosenStarts = starts
                    selectedBatches = selected
                    preview()
                }
            }.show()
    }

    private fun exportReview() {
        val snapshot = proposals
        val candidates = detection?.candidates.orEmpty()
        val selected = chosenStarts.toSet()
        val mode = if (personal.isChecked) "PERSONAL" else "RELEASE"
        val useFallback = fallback.isChecked
        CompanionDialogBuilder(this).setTitle("Export complete date review?")
            .setMessage("Includes local music paths, indexed years, timestamps and all proposed dates. Only share with people you trust.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Export") { _, _ ->
                LibraryReviewExport.share(this, "date-review") { out ->
                    fun line(obj: org.json.JSONObject) { out.write(obj.toString()); out.write("\n") }
                    line(org.json.JSONObject().put("revision", BuildConfig.GIT_REVISION)
                        .put("mode", mode).put("fallback", useFallback)
                        .put("zone", zone.id).put("proposals", snapshot.size))
                    for (group in candidates) {
                        line(org.json.JSONObject().put("type", "batch").put("start", group.start)
                            .put("end", group.end).put("count", group.tracks.size)
                            .put("selected", group.start in selected))
                    }
                    for (row in snapshot) {
                        val t = row.track
                        line(org.json.JSONObject().put("type", "proposal").put("id", t.key)
                            .put("filename", t.filename).put("folder", t.folder)
                            .put("artist", t.artist).put("title", t.title).put("album", t.album)
                            .put("year", t.year).put("original", t.dateAdded ?: org.json.JSONObject.NULL)
                            .put("fileModified", t.fileModified ?: org.json.JSONObject.NULL)
                            .put("proposed", row.date ?: org.json.JSONObject.NULL).put("source", row.source))
                    }
                }
            }.show()
    }

    private fun showProposal(row: DateAddedReconstruction.Proposal) {
        CompanionDialogBuilder(this)
            .setTitle(row.track.title)
            .setMessage(row.track.artist + "\n" + row.track.filename + "\n\nCurrent date added\n" +
                dateTime(row.track.dateAdded!!) + "\n\nProposed date added\n" +
                (row.date?.let(::date) ?: "Unchanged") + "\n\nEvidence\n" + row.source +
                "\n\nPreview only. No date is written.")
            .setPositiveButton("Close", null).show()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Portrait-only companion; keep current review state.
    }

    private fun preview() {
        val current = selectedBatches
        if (current.isEmpty() || panel.job!=null) return
        showSetup()
        val mode = if (personal.isChecked) DateAddedReconstruction.Mode.PERSONAL else DateAddedReconstruction.Mode.RELEASE
        val useFallback = fallback.isChecked
        val token = ++generation
        task?.cancel(true)
        status.text = "Preparing review…"
        proposals = emptyList()
        list.adapter = null
        setBusy(true)
        scan.isEnabled = false
        val op=panel.begin("Date Added · Preview") { cancelWork() }
        val evidence = library
        task = worker.submit {
            val result = runCatching { DateAddedReconstruction.proposeSelected(current, mode, useFallback, zone, evidence) { done, total ->
                op.await()
                op.progress("Preparing estimates",done,total)
                runOnUiThread {
                    if (token == generation && !isDestroyed && !isFinishing) {
                        status.text = "Preparing review · " + done + " / " + total
                        skin.progress(progress, done, total)
                    }
                }
            } }
            runOnUiThread {
                if (token != generation || isDestroyed || isFinishing) return@runOnUiThread
                task = null
                scan.isEnabled = true
                setBusy(false)
                panel.end(if(result.isSuccess) "Preview ready" else "Preview failed")
                val proposals = result.getOrElse {
                    status.text = "Could not prepare preview. Retry."
                    return@runOnUiThread
                }
                this@DateAddedReconstructionActivity.proposals = proposals
                status.text = chosenStarts.size.toString() + " selected batches · " +
                    current.sumOf { it.tracks.size } + " tracks · " + proposals.count { it.date != null } + " estimates"
                filterIndex = 0
                openResults.visibility = android.view.View.VISIBLE
                showResults()
                android.util.Log.i("GoneSmart", "DateAdded | revision=" + BuildConfig.GIT_REVISION +
                    " | mode=" + mode + " | cohort=" + current.sumOf { it.tracks.size } + " | estimates=" +
                    proposals.count { it.date != null } + " | sources=" +
                    proposals.groupingBy { it.source }.eachCount())
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        openResults.visibility = if (!busy && proposals.isNotEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        cancel.visibility = if (busy) android.view.View.VISIBLE else android.view.View.GONE
        cancel.isEnabled = busy
        chooseBatches.isEnabled = !busy
        personal.isEnabled = !busy
        release.isEnabled = !busy
        fallback.isEnabled = !busy && personal.isChecked
        if (busy) skin.progress(progress, 0, 0) else progress.visibility = android.view.View.GONE
    }

    private fun cancelWork() {
        resumeState.edit().remove("date").apply()
        panel.end("Cancelled")
        generation++
        task?.cancel(true)
        task = null
        selectedBatches = emptyList()
        library = emptyList()
        detection = null
        chosenStarts = emptySet()
        proposals = emptyList()
        chooseBatches.visibility = android.view.View.GONE
        list.adapter = null
        scan.isEnabled = true
        setBusy(false)
        status.text = "Cancelled. No dates changed."
    }

    override fun onDestroy() {
        generation++
        task?.cancel(true)
        if(::panel.isInitialized) panel.close()
        worker.shutdownNow()
        super.onDestroy()
    }
}
