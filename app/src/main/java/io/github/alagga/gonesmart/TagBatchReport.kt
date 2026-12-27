package io.github.alagga.gonesmart

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import org.json.JSONObject

internal object TagBatchReport {
    data class Issue(val name:String,val state:String,val reason:String,val song:String) {
        val category=when {
            state=="stopped" -> "Stopped · check Undo history"
            state=="rolled-back" -> "Rolled back"
            state=="partial" -> "Partially applied"
            state=="invalid" -> "Selection"
            "MPEG" in reason -> "MP3 audio"
            "ID3" in reason || "frame" in reason -> "ID3 layout"
            "album" in reason.lowercase() -> "Album"
            "year" in reason.lowercase() -> "Year"
            "storage" in reason.lowercase() || "path" in reason.lowercase() -> "Storage"
            else -> "Other checks"
        }
        fun json()=JSONObject().put("filename",name).put("song",song).put("state",state)
            .put("group",category).put("reason",reason)
    }
    private fun file(context:Context,genre:Boolean)=File(context.noBackupFilesDir,if(genre) "genre-write-issues.jsonl" else "metadata-write-issues.jsonl")
    fun save(context:Context,summary:JSONObject,issues:List<Issue>,genre:Boolean)=runCatching {
        val bytes=buildString {
            appendLine(summary.put("checker",if(genre) "genre" else "metadata").put("revision",BuildConfig.GIT_REVISION).put("issues",issues.size))
            issues.forEach { appendLine(it.json()) }
        }.toByteArray()
        TagLedger.atomic(file(context,genre),bytes)
    }.onFailure { android.util.Log.w("GoneSmart","TagLibrary | cannot save issue report") }.isSuccess

    fun share(activity:AppCompatActivity,genre:Boolean) {
        val report=file(activity,genre)
        if(!report.isFile) {
            android.widget.Toast.makeText(activity,"No write report available",android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        LibraryReviewExport.share(activity,if(genre) "genre-failures" else "tag-failures") { out ->
            report.bufferedReader().useLines { lines -> lines.forEach { out.write(it+"\n") } }
        }
    }
}
