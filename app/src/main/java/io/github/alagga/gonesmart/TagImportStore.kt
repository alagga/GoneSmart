package io.github.alagga.gonesmart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.UUID
import io.github.alagga.gonesmart.TagReviewSession.Snapshot

internal object TagImportStore {
    const val CLEAR="clear_promotional_tags"
    fun clearPromotions(c:Context)=prefs(c).getBoolean(CLEAR,false)
    const val COUNT="pending"
    const val ENABLED="generation"
    const val STATUS="status"
    const val SIGNAL="io.github.alagga.gonesmart.GMMP_IMPORT_FINISHED"
    const val TOKEN="tag_import_token"
    const val INBOX="new_tag_review"
    fun prefs(c:Context)=c.getSharedPreferences("tag-import-v1",Context.MODE_PRIVATE)
    fun generation(c:Context)=prefs(c).getString(ENABLED,null)
    fun count(c:Context)=prefs(c).getInt(COUNT,0)
    private fun file(c:Context)=File(c.noBackupFilesDir,"tag-import-review.bin")
    @Synchronized fun load(c:Context):Snapshot {
        val target=file(c)
        return if(target.exists()) TagReviewSession.load(target) else TagImportPolicy.empty()
    }
    @Synchronized fun save(c:Context,s:Snapshot,opened:Set<String>) {
        val merged=TagImportPolicy.merge(load(c),s,opened)
        TagReviewSession.save(file(c),merged)
        prefs(c).edit().putInt(COUNT,merged.rows.size).commit()
    }
    @Synchronized fun enqueue(c:Context,row:TagReviewSession.Row) {
        if(load(c).rows.none { it.track.key==row.track.key })
            save(c,TagImportPolicy.empty().copy(rows=listOf(row)),emptySet())
    }

    private fun db(c:Context)=SQLiteDatabase.openOrCreateDatabase(File(c.noBackupFilesDir,"tag-import.db"),null)
    @Synchronized fun enable(c:Context,tracks:List<TagAuditTrack>,clear:Boolean) {
        check(generation(c)==null)
        val generation=UUID.randomUUID().toString()
        db(c).use { d ->
            d.beginTransaction()
            try {
                d.execSQL("CREATE TABLE IF NOT EXISTS known(song TEXT PRIMARY KEY,path TEXT)")
                d.execSQL("CREATE TABLE IF NOT EXISTS setup(epoch TEXT)")
                d.execSQL("DELETE FROM known")
                d.execSQL("DELETE FROM setup")
                d.execSQL("INSERT INTO setup VALUES(?)",arrayOf(generation))
                d.compileStatement("INSERT INTO known VALUES(?,?)").use { statement ->
                    for(t in tracks) {
                        statement.bindString(1,t.key)
                        statement.bindString(2,t.testWriteProof.orEmpty())
                        statement.executeInsert()
                    }
                }
                d.setTransactionSuccessful()
            } finally { d.endTransaction() }
        }
        check(prefs(c).edit().putBoolean(CLEAR,clear).putString(ENABLED,generation).putString(STATUS,"Watching for new MP3s").commit())
    }
    @Synchronized fun disable(c:Context) {
        prefs(c).edit().remove(ENABLED).remove(STATUS).commit()
    }
    private fun verify(d:SQLiteDatabase,g:String) {
        d.rawQuery("SELECT epoch FROM setup",null).use { check(it.moveToFirst() && it.getString(0)==g) }
    }
    fun pending(c:Context,g:String,tracks:List<TagAuditTrack>):List<TagAuditTrack> {
        val ids=hashSetOf<String>()
        val paths=hashSetOf<String>()
        db(c).use { d ->
            verify(d,g)
            d.rawQuery("SELECT song,path FROM known",null).use { r ->
                while(r.moveToNext()) { ids.add(r.getString(0)); paths.add(r.getString(1)) }
            }
        }
        return TagImportPolicy.fresh(tracks,ids,paths)
    }
    @Synchronized fun mark(c:Context,g:String,track:TagAuditTrack) {
        check(generation(c)==g)
        db(c).use { d ->
            verify(d,g)
            d.execSQL("INSERT INTO known VALUES(?,?)",arrayOf(track.key,checkNotNull(track.testWriteProof)))
        }
    }
}
