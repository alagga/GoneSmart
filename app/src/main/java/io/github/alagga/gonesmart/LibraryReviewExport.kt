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
    fun shareAiReview(activity: AppCompatActivity, payload: () -> String) {
        val app = activity.applicationContext
        Thread({
            var output: File? = null
            try {
                val dir = File(app.cacheDir, "diagnostics").apply { mkdirs() }
                output = File(dir, "GoneSmart-ai-review-" + System.currentTimeMillis() + ".json")
                output.writeText(payload(), Charsets.UTF_8)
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
                    if (!activity.isFinishing && !activity.isDestroyed)
                        activity.startActivity(Intent.createChooser(intent, "Share AI review"))
                }
            } catch (e: Exception) {
                output?.delete()
                Log.w("GoneSmart", "LibraryReview | AI export failed: " + e.javaClass.simpleName)
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed)
                        Toast.makeText(activity, "AI review export failed.", Toast.LENGTH_LONG).show()
                }
            }
        }, "GoneSmart-AiReviewExport").start()
    }

    fun share(activity: AppCompatActivity, name: String, write: (java.io.Writer) -> Unit) {
        val app = activity.applicationContext
        Thread({
            var output: File? = null
            try {
                val dir = File(app.cacheDir, "diagnostics").apply { mkdirs() }
                output = File(dir, "GoneSmart-" + name + "-" + System.currentTimeMillis() + ".zip")
                // Keep only recent exports from these tools; never touch other diagnostics.
                dir.listFiles()?.filter { it.name.startsWith("GoneSmart-tag-review-") ||
                    it.name.startsWith("GoneSmart-date-review-") }?.sortedByDescending { it.lastModified() }
                    ?.drop(3)?.forEach { it.delete() }
                ZipOutputStream(output.outputStream().buffered()).use { zip ->
                    zip.putNextEntry(ZipEntry(name + ".jsonl"))
                    val writer = zip.writer(Charsets.UTF_8).buffered()
                    write(writer)
                    writer.flush()
                    zip.closeEntry()
                }
                val uri = FileProvider.getUriForFile(app, app.packageName + ".diagnostic-files", output)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = android.content.ClipData.newRawUri("GoneSmart review", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed)
                        activity.startActivity(Intent.createChooser(intent, "Share review report"))
                }
            } catch (e: Exception) {
                output?.delete()
                Log.w("GoneSmart", "LibraryReview | export failed: " + e.javaClass.simpleName)
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed)
                        Toast.makeText(activity, "Review export failed.", Toast.LENGTH_LONG).show()
                }
            }
        }, "GoneSmart-ReviewExport").start()
    }
}
