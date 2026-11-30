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
    private val worker = Executors.newSingleThreadExecutor()
    private var task: Future<*>? = null
    private var generation = 0
    private var batch: DateAddedReconstruction.Batch? = null
    private var library = emptyList<TagAuditTrack>()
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screen = skin.root("Date Added Reconstruction")
        val root = skin.body(screen)
        root.addView(skin.text("Restore the order of your original library import. Review only; no dates are changed."))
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
            text = "Fall back to release year"; isChecked = true
            setTextColor(LibraryToolUi.SECONDARY); buttonTintList = radioColors
        }
        root.addView(fallback)
        scan = skin.button("Find initial import", primary = true) { startScan() }
        root.addView(scan)
        cancel = skin.button("Cancel") { cancelWork() }.apply { visibility = android.view.View.GONE }
        root.addView(cancel)
        status = skin.text("Ready to scan", 14f, LibraryToolUi.TEXT, true)
        root.addView(status)
        progress = skin.progress()
        root.addView(progress)
        list = ListView(this).also(skin::list)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        modes.setOnCheckedChangeListener { _, _ -> fallback.isEnabled = personal.isChecked; preview() }
        fallback.setOnCheckedChangeListener { _, _ -> preview() }
        setContentView(screen)
    }

    private fun date(value: Long) = Instant.ofEpochMilli(value).atZone(zone).toLocalDate().toString()

    private fun startScan() {
        val token = ++generation
        task?.cancel(true)
        batch = null
        library = emptyList()
        list.adapter = null
        scan.isEnabled = false
        setBusy(true)
        status.text = "Reading current GMMP library and available file timestamps…"
        task = worker.submit {
            val result = runCatching {
                val tracks = TagAuditLiveLibrary.request(applicationContext, chronology = true) { label, done, total ->
                    runOnUiThread {
                        if (token == generation && !isDestroyed && !isFinishing) {
                            status.text = label; skin.progress(progress, done, total)
                        }
                    }
                }
                runOnUiThread { if (token == generation && !isDestroyed) {
                    status.text = "Finding initial import…"; skin.progress(progress, 0, 0)
                } }
                tracks to DateAddedReconstruction.detect(tracks, System.currentTimeMillis())
            }
            runOnUiThread {
                if (token != generation || isDestroyed || isFinishing) return@runOnUiThread
                task = null
                scan.isEnabled = true
                setBusy(false)
                result.onSuccess { (tracks, detection) ->
                    if (detection == null) status.text = "No sufficiently supported initial import candidate."
                    else {
                        val candidate = detection.batch
                        status.text = "Review possible initial import: " + candidate.tracks.size + " tracks"
                        androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle("Confirm initial import candidate")
                            .setMessage(date(candidate.start) + " – " + date(candidate.end) + "\n" +
                                candidate.tracks.size + " of " + detection.totalTracks + " tracks; " +
                                detection.earlierTracks + " earlier tracks excluded. " +
                                (if (detection.dominantCandidate) "A dominant batch was found despite earlier preserved dates. " else "") +
                                "Only confirm if this was your original import. No dates will be changed.")
                            .setNegativeButton("Not the initial import") { _, _ -> status.text = "Candidate rejected; no changes." }
                            .setPositiveButton("Preview this batch") { _, _ -> library = tracks; batch = candidate; preview() }
                            .show()
                    }
                }.onFailure { status.text = it.message ?: "Library scan failed." }
            }
        }
    }

    private fun preview() {
        val current = batch ?: return
        val mode = if (personal.isChecked) DateAddedReconstruction.Mode.PERSONAL else DateAddedReconstruction.Mode.RELEASE
        val useFallback = fallback.isChecked
        val token = ++generation
        task?.cancel(true)
        status.text = "Preparing review…"
        setBusy(true)
        scan.isEnabled = false
        val evidence = library
        task = worker.submit {
            val proposals = DateAddedReconstruction.propose(current, mode, useFallback, zone, evidence)
            val labels = proposals.map { row ->
                row.track.artist + " — " + row.track.title + "\n" +
                    date(row.track.dateAdded!!) + " → " + (row.date?.let(::date) ?: "Unchanged") +
                    "\n" + row.source
            }
            runOnUiThread {
                if (token != generation || isDestroyed || isFinishing) return@runOnUiThread
                task = null
                scan.isEnabled = true
                setBusy(false)
                status.text = "Confirmed preview cohort: " + date(current.start) + " · " +
                    current.tracks.size + " tracks · " + proposals.count { it.date != null } + " estimates"
                list.adapter = skin.rows(labels) { it }
                android.util.Log.i("GoneSmart", "DateAdded | revision=" + BuildConfig.GIT_REVISION +
                    " | mode=" + mode + " | cohort=" + current.tracks.size + " | estimates=" +
                    proposals.count { it.date != null } + " | sources=" +
                    proposals.groupingBy { it.source }.eachCount())
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        cancel.visibility = if (busy) android.view.View.VISIBLE else android.view.View.GONE
        cancel.isEnabled = busy
        if (busy) skin.progress(progress, 0, 0) else progress.visibility = android.view.View.GONE
    }

    private fun cancelWork() {
        generation++
        task?.cancel(true)
        task = null
        batch = null
        library = emptyList()
        list.adapter = null
        scan.isEnabled = true
        setBusy(false)
        status.text = "Cancelled. No dates changed."
    }

    override fun onDestroy() {
        generation++
        task?.cancel(true)
        worker.shutdownNow()
        super.onDestroy()
    }
}
