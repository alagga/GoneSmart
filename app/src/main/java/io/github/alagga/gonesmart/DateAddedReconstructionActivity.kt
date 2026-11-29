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
    private val zone = ZoneId.systemDefault()
    private lateinit var status: TextView
    private lateinit var scan: Button
    private lateinit var personal: RadioButton
    private lateinit var release: RadioButton
    private lateinit var fallback: CheckBox
    private lateinit var list: ListView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 0, 24, 16) }
        root.addView(MaterialToolbar(this).apply {
            title = "Date Added Reconstruction"
            navigationIcon = AppCompatResources.getDrawable(this@DateAddedReconstructionActivity, R.drawable.ic_arrow_back_24)
            navigationContentDescription = "Back"
            setNavigationOnClickListener { finish() }
        })
        root.addView(TextView(this).apply {
            text = "Initial import only. Estimated dates are not historical proof. No changes will be written."
        })
        personal = RadioButton(this).apply { text = "Personal Date Added"; id = android.view.View.generateViewId() }
        release = RadioButton(this).apply { text = "Release Chronology"; id = android.view.View.generateViewId() }
        val modes = RadioGroup(this).apply { addView(personal); addView(release); check(personal.id) }
        root.addView(modes)
        fallback = CheckBox(this).apply { text = "Fall back to release year"; isChecked = true }
        root.addView(fallback)
        scan = Button(this).apply { text = "Find initial import"; setOnClickListener { startScan() } }
        root.addView(scan)
        status = TextView(this)
        root.addView(status)
        list = ListView(this)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        modes.setOnCheckedChangeListener { _, _ -> fallback.isEnabled = personal.isChecked; preview() }
        fallback.setOnCheckedChangeListener { _, _ -> preview() }
        setContentView(root)
    }

    private fun date(value: Long) = Instant.ofEpochMilli(value).atZone(zone).toLocalDate().toString()

    private fun startScan() {
        val token = ++generation
        task?.cancel(true)
        batch = null
        list.adapter = null
        scan.isEnabled = false
        status.text = "Reading current GMMP library and available file timestamps…"
        task = worker.submit {
            val result = runCatching {
                DateAddedReconstruction.initialBatch(
                    TagAuditLiveLibrary.request(applicationContext, chronology = true), System.currentTimeMillis())
            }
            runOnUiThread {
                if (token != generation || isDestroyed || isFinishing) return@runOnUiThread
                scan.isEnabled = true
                result.onSuccess {
                    batch = it
                    if (it == null) status.text = "No sufficiently large earliest import detected. No later batches considered."
                    else preview()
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
        task = worker.submit {
            val proposals = DateAddedReconstruction.propose(current, mode, useFallback, zone)
            val labels = proposals.map { row ->
                row.track.artist + " — " + row.track.title + "\n" +
                    date(row.track.dateAdded!!) + " → " + (row.date?.let(::date) ?: "Unchanged") +
                    "\n" + row.source
            }
            runOnUiThread {
                if (token != generation || isDestroyed || isFinishing) return@runOnUiThread
                status.text = "Earliest import candidate: " + date(current.start) + " · " +
                    current.tracks.size + " tracks · " + proposals.count { it.date != null } + " estimates"
                list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
            }
        }
    }

    override fun onDestroy() {
        generation++
        task?.cancel(true)
        worker.shutdownNow()
        super.onDestroy()
    }
}
