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
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import com.google.android.material.appbar.MaterialToolbar
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** User-started, companion-only metadata preview. No file or database writes. */
class TagAuditActivity : AppCompatActivity() {
    private data class Row(val track: TagAuditTrack, val findings: List<TagAuditFinding>, val canLookup: Boolean)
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
    private lateinit var genreScan: Button
    private lateinit var fieldButton: Button
    private var genreMode = false
    private val metadataFields = listOf("Title", "Artist", "Album", "Album artist", "Composer", "Remixer", "Year")
    private var chosenFields = metadataFields.toSet()
    private lateinit var genres: Button
    private lateinit var cancel: Button
    private lateinit var progress: com.google.android.material.progressindicator.LinearProgressIndicator
    private val skin by lazy { LibraryToolUi(this) }
    private val lastFm by lazy { LastFmClient(BuildConfig.LASTFM_API_KEY) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screen = skin.root("ID3 Tag Checker")
        val root = skin.body(screen)
        scope = skin.text("Review tags in your GMMP library. Read-only preview.")
        root.addView(scope)
        fun button(label: String, action: () -> Unit) = skin.button(label,
            primary = label == "Check metadata", action = action)
        scan = button("Check metadata") { startScan(false) }
        genreScan = button("Check genres") { startScan(true) }
        val modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        modes.addView(scan, LinearLayout.LayoutParams(0, skin.dp(58), 1f).apply { marginEnd = skin.dp(4) })
        modes.addView(genreScan, LinearLayout.LayoutParams(0, skin.dp(58), 1f).apply { marginStart = skin.dp(4) })
        root.addView(modes)
        fieldButton = button("Tag fields") { chooseFields() }
        root.addView(fieldButton)
        status = skin.text("Choose a scan to get started", 14f, LibraryToolUi.TEXT, true)
        root.addView(status)
        progress = skin.progress()
        root.addView(progress)
        val filters = android.widget.Spinner(this)
        filters.adapter = skin.choices(listOf("All findings", "Clear text changes", "Needs review", "Unresolved", "All tracks"))
        filters.background = skin.rounded(LibraryToolUi.SURFACE)
        filters.setPopupBackgroundDrawable(skin.rounded(LibraryToolUi.SURFACE))
        filters.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                filter = position
                render()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        root.addView(filters)
        selection = skin.text(size = 12f)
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
        root.addView(button("Change history / Undo") {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Change history")
                .setMessage("No changes have been written. Persistent backup and undo will be available only after the native GMMP tag writer is verified.")
                .setPositiveButton("OK", null).show()
        })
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
            skin.list(this)
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
            setOnItemClickListener { _, _, position, _ ->
                val row = visible.getOrNull(position) ?: return@setOnItemClickListener
                if (isItemChecked(position)) selected.add(row.track.key) else selected.remove(row.track.key)
                updateSelection()
            }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(screen)
        setBusy(false)
        render()
    }

    private fun chooseFields() {
        val choices = metadataFields.map { it in chosenFields }.toBooleanArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Metadata fields to review")
            .setMultiChoiceItems(metadataFields.toTypedArray(), choices) { _, i, checked -> choices[i] = checked }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Apply filter") { _, _ ->
                chosenFields = metadataFields.filterIndexed { i, _ -> choices[i] }.toSet()
                selected.clear()
                render()
            }.show()
    }

    private fun startScan(genresOnly: Boolean) {
        genreMode = genresOnly
        val token = begin("Reading current GMMP library…")
        rows = emptyList(); selected.clear(); lookedUp.clear(); render()
        scope.text = "Live GMMP index, not raw file tags. Native file-tag reader is not verified yet."
        task = worker.submit {
            try {
                val tracks = TagAuditLiveLibrary.request(applicationContext) { label, done, total ->
                    post(token) { status.text = label; skin.progress(progress, done, total) }
                }
                val inspected = inspect(tracks) { done ->
                    post(token) {
                        status.text = "Checking tags · " + done + " / " + tracks.size
                        skin.progress(progress, done, tracks.size)
                    }
                }
                post(token) {
                    rows = inspected
                    status.text = "Read " + rows.size + " current GMMP tracks. " +
                        if (genresOnly) "Start online lookup to review eligible genres. Suspect Artist/Title tags are skipped." else "Review the selected tag fields."
                    report("Tag audit live scan: " + rows.size + " tracks; genreMode=" + genresOnly)
                    finishWork()
                }
            } catch (error: Exception) {
                post(token) { failed(error.message ?: "GMMP library read failed.") }
            }
        }
    }

    private fun inspect(tracks: List<TagAuditTrack>, progress: (Int) -> Unit): List<Row> {
        val evidence = TagAuditArtistEvidence(tracks)
        progress(0)
        return tracks.mapIndexed { index, track ->
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val findings = TagAuditPolicy.inspect(track, evidence)
            if (index % 250 == 0 || index == tracks.lastIndex) progress(index + 1)
            Row(track, findings, TagAuditPolicy.canLookup(track, evidence))
        }
    }

    private fun lookupGenres() {
        if (!lastFm.isConfigured()) {
            Toast.makeText(this, "Last.fm API key is not configured in this build.", Toast.LENGTH_LONG).show()
            return
        }
        val candidates = rows.filter { (selected.isEmpty() || it.track.key in selected) &&
            it.track.key !in lookedUp && it.canLookup }.take(100)
        if (candidates.isEmpty()) {
            status.text = "No remaining eligible tracks. Resolve local Artist/Title findings and rescan before online lookup."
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
                    skin.progress(progress, index + 1, candidates.size)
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
        genreScan.isEnabled = !busy
        fieldButton.isEnabled = !busy && !genreMode
        fieldButton.visibility = if (genreMode) android.view.View.GONE else android.view.View.VISIBLE
        genres.visibility = if (genreMode) android.view.View.VISIBLE else android.view.View.GONE
        genres.isEnabled = !busy && genreMode && rows.isNotEmpty()
        cancel.isEnabled = busy
        cancel.visibility = if (busy) android.view.View.VISIBLE else android.view.View.GONE
        if (busy) skin.progress(progress, 0, 0) else progress.visibility = android.view.View.GONE
    }

    private fun render() {
        if (!::list.isInitialized) return
        visible = rows.map { row -> row.copy(findings = row.findings.filter {
            if (genreMode) it.field == "Genre" else it.field in chosenFields
        }) }.filter { row ->
            when (filter) {
                1 -> row.findings.isNotEmpty() && row.findings.all { it.confidence == TagAuditConfidence.CLEAR_TEXT }
                2 -> row.findings.any { it.confidence == TagAuditConfidence.REVIEW }
                3 -> row.findings.any { it.proposed == null }
                4 -> true
                else -> row.findings.isNotEmpty()
            }
        }
        list.adapter = skin.rows(visible.map { row ->
            val track = row.track
            val details = row.findings.joinToString("\n") { finding ->
                finding.field + ": " + finding.before.ifBlank { "(empty / unverified)" } +
                    (finding.proposed?.let { " → " + it } ?: "") + "\n" + finding.reason
            }
            track.artist.ifBlank { "Unknown artist" } + " — " + track.title.ifBlank { track.filename } +
                "\n" + track.filename + "\n" + details.ifBlank { "No local findings" }
        }, checked = true)
        list.clearChoices()
        visible.forEachIndexed { index, row -> if (row.track.key in selected) list.setItemChecked(index, true) }
        fieldButton.text = "Tag fields (" + chosenFields.size + ")"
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
