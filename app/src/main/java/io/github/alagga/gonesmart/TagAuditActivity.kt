package io.github.alagga.gonesmart

import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import com.google.android.material.appbar.MaterialToolbar
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** User-started, companion-only metadata preview. No file or database writes. */
class TagAuditActivity : AppCompatActivity() {
    private data class Row(val track: TagAuditTrack, val findings: List<TagAuditFinding>)
    private val worker = Executors.newSingleThreadExecutor()
    private var task: Future<*>? = null
    private var generation = 0
    private var rows = emptyList<Row>()
    private var visible = emptyList<Row>()
    private val selected = mutableSetOf<String>()
    private val lookedUp = mutableSetOf<String>()
    private var filter = 0
    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var scope: TextView
    private lateinit var selection: TextView
    private lateinit var scan: Button
    private lateinit var snapshot: Button
    private lateinit var genres: Button
    private lateinit var cancel: Button
    private val lastFm by lazy { LastFmClient(BuildConfig.LASTFM_API_KEY) }
    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) startScan(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(8))
        }
        val toolbar = MaterialToolbar(this).apply {
            title = "ID3 Tag Checker"
            navigationIcon = AppCompatResources.getDrawable(this@TagAuditActivity, R.drawable.ic_arrow_back_24)
            navigationContentDescription = "Back"
            setNavigationOnClickListener { finish() }
        }
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(56)))
        scope = TextView(this).apply {
            text = "Read-only preview. Choose your music folder to inspect file metadata, or preview the last GMMP Wrapped library snapshot."
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(scope)
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { action() }
        }
        scan = button("Scan music folder") { pickTree.launch(null) }
        snapshot = button("Preview GMMP snapshot") { loadSnapshot() }
        root.addView(scan)
        root.addView(snapshot)
        status = TextView(this)
        root.addView(status)
        val filters = android.widget.Spinner(this)
        filters.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            listOf("All findings", "Clear text changes", "Needs review", "Genre findings", "All tracks"))
        filters.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                filter = position
                render()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        root.addView(filters)
        selection = TextView(this)
        root.addView(selection)
        val selectionButtons = LinearLayout(this)
        selectionButtons.addView(button("Select visible") {
            selected.addAll(visible.map { it.track.key }); render()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        selectionButtons.addView(button("Clear selection") { selected.clear(); render() },
            LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(selectionButtons)
        genres = button("Look up genres (next 100)") { lookupGenres() }
        root.addView(genres)
        cancel = button("Cancel") {
            generation++
            task?.cancel(true)
            task = null
            status.text = "Cancelled. No files changed."
            report("Tag audit cancelled")
            setBusy(false)
        }
        root.addView(cancel)
        list = ListView(this).apply {
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
            setOnItemClickListener { _, _, position, _ ->
                val row = visible.getOrNull(position) ?: return@setOnItemClickListener
                if (isItemChecked(position)) selected.add(row.track.key) else selected.remove(row.track.key)
                updateSelection()
            }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        setBusy(false)
        render()
    }

    private fun startScan(uri: android.net.Uri) {
        val token = begin("Scanning selected music folder…")
        rows = emptyList(); selected.clear(); lookedUp.clear(); render()
        scope.text = "Selected folder (including subfolders). Android-extracted metadata; dedicated remixer frames are not yet readable."
        task = worker.submit {
            try {
                val result = TagAuditFileReader.scan(applicationContext, uri) { count ->
                    post(token) { status.text = "Scanned " + count + " tracks…" }
                }
                val inspected = inspect(result.tracks)
                post(token) {
                    rows = inspected
                    status.text = "Scanned " + rows.size + " tracks; " + result.unreadable +
                        " unreadable files/folders." + if (result.limited) " Scan limit reached; results incomplete." else ""
                    report("Tag audit scanned " + rows.size + " tracks; unreadable=" + result.unreadable +
                        "; limited=" + result.limited)
                    finishWork()
                }
            } catch (_: Exception) {
                post(token) { failed("Folder scan failed. Check access and retry.") }
            }
        }
    }

    private fun loadSnapshot() {
        val token = begin("Reading GMMP snapshot…")
        rows = emptyList(); selected.clear(); lookedUp.clear(); render()
        task = worker.submit {
            try {
                val data = WrappedSnapshotStore(applicationContext).latest()
                val inspected = inspect(data?.tracks.orEmpty().map { track ->
                    TagAuditTrack(track.id.toString(), track.path.substringAfterLast('/'),
                        track.title, track.artist, track.album, track.genre)
                })
                post(token) {
                    rows = inspected
                    scope.text = if (data == null) "No Wrapped snapshot. Open GMMP and generate a Wrapped snapshot first, or scan your music folder."
                    else "GMMP index snapshot: " + Date(data.capturedAt) + ". May be stale; not verified against file tags."
                    status.text = "Reviewed " + rows.size + " indexed tracks."
                    report("Tag audit snapshot preview: " + rows.size + " indexed tracks")
                    finishWork()
                }
            } catch (_: Exception) {
                post(token) { failed("Snapshot preview failed.") }
            }
        }
    }

    private fun inspect(tracks: List<TagAuditTrack>): List<Row> {
        return tracks.map { track ->
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            Row(track, TagAuditPolicy.inspect(track))
        }
    }

    private fun lookupGenres() {
        if (!lastFm.isConfigured()) {
            Toast.makeText(this, "Last.fm API key is not configured in this build.", Toast.LENGTH_LONG).show()
            return
        }
        val candidates = rows.filter { (selected.isEmpty() || it.track.key in selected) &&
            it.track.key !in lookedUp && TagAuditPolicy.canLookup(it.track) }.take(100)
        if (candidates.isEmpty()) {
            status.text = "No remaining eligible tracks in this selection."
            return
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Look up genres on Last.fm?")
            .setMessage("Send artist and full track title (including remix) for up to " + candidates.size +
                " tracks. No filenames, audio, or tags will be written. Suggestions require review.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Look up") { _, _ -> runGenreLookup(candidates) }
            .show()
    }

    private fun runGenreLookup(candidates: List<Row>) {
        val token = begin("Looking up track genres…")
        task = worker.submit {
            val updates = mutableMapOf<String, TagAuditFinding?>()
            var failure = false
            for ((index, row) in candidates.withIndex()) {
                if (Thread.currentThread().isInterrupted) return@submit
                try {
                    val tags = lastFm.getTrackGenreTagsForAudit(row.track.artist, row.track.title)
                    updates[row.track.key] = TagAuditPolicy.genreSuggestion(row.track, tags)
                    if (index < candidates.lastIndex) Thread.sleep(1100)
                } catch (_: InterruptedException) {
                    return@submit
                } catch (_: Exception) {
                    failure = true
                    break
                }
                if (index % 5 == 0) post(token) {
                    status.text = "Looked up " + (index + 1) + " of " + candidates.size
                }
            }
            post(token) {
                lookedUp.addAll(updates.keys)
                rows = rows.map { row ->
                    val suggestion = updates[row.track.key]
                    if (suggestion == null) row else row.copy(findings = row.findings.filterNot { it.field == "Genre" } + suggestion)
                }
                status.text = "Looked up " + updates.size + " tracks; " + updates.values.count { it != null } +
                    " genre suggestions." + if (failure) " Provider failed; retry remaining tracks later." else ""
                report("Tag audit genre lookup: " + updates.size + " tracks; failed=" + failure)
                finishWork()
            }
        }
    }

    private fun begin(message: String): Int {
        generation++
        status.text = message
        setBusy(true)
        return generation
    }

    private fun post(token: Int, action: () -> Unit) = runOnUiThread {
        if (token == generation && !isDestroyed && !isFinishing) action()
    }

    private fun finishWork() {
        task = null
        setBusy(false)
        render()
    }

    private fun failed(message: String) {
        status.text = message
        report(message)
        finishWork()
    }

    private fun setBusy(busy: Boolean) {
        scan.isEnabled = !busy
        snapshot.isEnabled = !busy
        genres.isEnabled = !busy && rows.isNotEmpty()
        cancel.isEnabled = busy
    }

    private fun render() {
        if (!::list.isInitialized) return
        visible = rows.filter { row ->
            when (filter) {
                1 -> row.findings.isNotEmpty() && row.findings.all { it.confidence == TagAuditConfidence.CLEAR_TEXT }
                2 -> row.findings.any { it.confidence == TagAuditConfidence.REVIEW }
                3 -> row.findings.any { it.field == "Genre" }
                4 -> true
                else -> row.findings.isNotEmpty()
            }
        }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, visible.map { row ->
            val track = row.track
            val details = row.findings.joinToString("\n") { finding ->
                finding.field + ": " + finding.before.ifBlank { "(empty / unverified)" } +
                    (finding.proposed?.let { " → " + it } ?: "") + "\n" + finding.reason
            }
            track.artist.ifBlank { "Unknown artist" } + " — " + track.title.ifBlank { track.filename } +
                "\n" + track.filename + "\n" + details.ifBlank { "No local findings" }
        })
        list.clearChoices()
        visible.forEachIndexed { index, row -> if (row.track.key in selected) list.setItemChecked(index, true) }
        updateSelection()
    }

    private fun updateSelection() {
        selection.text = visible.size.toString() + " visible · " + selected.size + " selected · " +
            lookedUp.size + " genre lookups"
    }

    private fun report(message: String) {
        Log.i("GoneSmart", "TagAudit | revision=" + BuildConfig.GIT_REVISION + " | " + message)
        GoneSmartEventStore.record(applicationContext, GoneSmartRuntimeContract.MODE_NONE, message,
            appendEvent = true, eventOnly = true, category = GoneSmartRuntimeContract.CATEGORY_SYSTEM)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onDestroy() {
        generation++
        task?.cancel(true)
        worker.shutdownNow()
        super.onDestroy()
    }
}
