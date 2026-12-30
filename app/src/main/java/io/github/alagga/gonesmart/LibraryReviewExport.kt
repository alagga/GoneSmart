package io.github.alagga.gonesmart

import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

/** Explicit, bounded, private result export. Never flood Logcat or include
 * library metadata in routine logs. The chooser is the only share boundary. */
internal object LibraryReviewExport {
    private fun start(activity:AppCompatActivity):LibraryOperation {
        val op=LibraryOperation(activity,"Export review",activity.intent.getBooleanExtra("genres_only",false))
        val observer=object:androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner:androidx.lifecycle.LifecycleOwner) { op.command("Cancel") }
        }
        activity.lifecycle.addObserver(observer)
        LibraryOperation.main.postDelayed({
            if(activity.isDestroyed || activity.isFinishing || LibraryOperation.jobs[op.key]!==op) {
                activity.lifecycle.removeObserver(observer)
                return@postDelayed
            }
            val dialog=CompanionDialogBuilder(activity).setTitle("Export review")
                .setMessage("Preparing private report…").setCancelable(false)
                .setPositiveButton("Pause",null).setNegativeButton("Cancel") { _,_-> op.command("Cancel") }.show()
            val button=dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            button.setOnClickListener { op.command(if(op.gate.paused) "Resume" else "Pause") }
            op.listener={
                button.text=if(op.gate.paused) "Resume" else "Pause"
                if(op.gate.cancelled) dialog.dismiss()
            }
            op.cleanup={ dialog.dismiss(); activity.lifecycle.removeObserver(observer) }
        },1500)
        return op
    }
    private fun open(activity:AppCompatActivity,intent:Intent) {
        if(activity.isDestroyed || activity.isFinishing) return
        activity.lifecycle.addObserver(object:androidx.lifecycle.DefaultLifecycleObserver {
            override fun onResume(owner:androidx.lifecycle.LifecycleOwner) {
                owner.lifecycle.removeObserver(this)
                if(!activity.isFinishing) activity.startActivity(intent)
            }
        })
    }

    fun shareAiReview(activity: AppCompatActivity, cases:List<TagAiReviewPolicy.Case>) {
        val app = activity.applicationContext
        val op=start(activity)
        Thread({
            var output: File? = null
            try {
                val dir = File(app.cacheDir, "diagnostics").apply { mkdirs() }
                output = File(dir, "GoneSmart-ai-review-" + System.currentTimeMillis() + ".json")
                op.await()
                output.bufferedWriter(Charsets.UTF_8).use { writer ->
                    TagAiReviewJson.write(cases,writer) { n ->
                        op.await()
                        op.progress("Export AI review",n,cases.size)
                    }
                }
                op.await()
                dir.listFiles()?.filter { it.name.startsWith("GoneSmart-ai-review-") }
                    ?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { it.delete() }
                val uri = FileProvider.getUriForFile(app, app.packageName + ".diagnostic-files", output)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = android.content.ClipData.newRawUri("GoneSmart AI review", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                activity.runOnUiThread {
                    op.end("Report ready")
                    if(!op.gate.cancelled) open(activity,Intent.createChooser(intent, "Share AI review"))
                }
            } catch (e: Exception) {
                output?.delete()
                op.end("Export stopped")
                if(op.gate.cancelled) return@Thread
                Log.w("GoneSmart", "LibraryReview | AI export failed: " + e.javaClass.simpleName)
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed)
                        Toast.makeText(activity, "AI review export failed.", Toast.LENGTH_LONG).show()
                }
            }
        }, "GoneSmart-AiReviewExport").start()
    }

    fun share(activity: AppCompatActivity, name: String, write: (java.io.Writer) -> Unit) =
        shareZip(activity,name) { zip,op ->
            zip.putNextEntry(ZipEntry(name + ".jsonl"))
            val writer=zip.writer(Charsets.UTF_8).buffered()
            write(object:java.io.FilterWriter(writer) {
                override fun write(str:String,off:Int,len:Int) {
                    op.await()
                    super.write(str,off,len)
                }
            })
            op.await()
            writer.flush()
            zip.closeEntry()
        }

    fun shareLibrary(activity:AppCompatActivity,rows:List<TagReviewSession.Row>,genreOnly:Boolean=false) =
        shareZip(activity,if(genreOnly) "ai-genres" else "ai-library") { zip,op ->
            TagLibraryAi.export(rows,zip,genreOnly) { n -> op.await(); op.progress("Export AI library",n,rows.size) }
        }

    private fun shareZip(activity:AppCompatActivity,name:String,writeZip:(ZipOutputStream,LibraryOperation)->Unit) {
        val app = activity.applicationContext
        val op=start(activity)
        Thread({
            var output: File? = null
            try {
                val dir = File(app.cacheDir, "diagnostics").apply { mkdirs() }
                output = File(dir, "GoneSmart-" + name + "-" + System.currentTimeMillis() + ".zip")
                // Keep only recent exports from these tools; never touch other diagnostics.
                dir.listFiles()?.filter { it.name.startsWith("GoneSmart-ai-library-") || it.name.startsWith("GoneSmart-tag-review-") || it.name.startsWith("GoneSmart-tag-failures-") ||
                    it.name.startsWith("GoneSmart-date-review-") }?.sortedByDescending { it.lastModified() }
                    ?.drop(3)?.forEach { it.delete() }
                ZipOutputStream(output.outputStream().buffered()).use { zip ->
                    writeZip(zip,op)
                }
                val uri = FileProvider.getUriForFile(app, app.packageName + ".diagnostic-files", output)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = android.content.ClipData.newRawUri("GoneSmart review", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                activity.runOnUiThread {
                    op.end("Report ready")
                    if(!op.gate.cancelled) open(activity,Intent.createChooser(intent, "Share review report"))
                }
            } catch (e: Exception) {
                output?.delete()
                op.end("Export stopped")
                if(op.gate.cancelled) return@Thread
                Log.w("GoneSmart", "LibraryReview | export failed: " + e.javaClass.simpleName)
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed)
                        Toast.makeText(activity, "Review export failed.", Toast.LENGTH_LONG).show()
                }
            }
        }, "GoneSmart-ReviewExport").start()
    }
}
