package io.github.alagga.gonesmart

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Companion-private persistent queue/cache. No GMMP SQL and no raw file writes. */
internal class GenreAuditStore private constructor(context: Context, metadata: Boolean) :
    SQLiteOpenHelper(context.applicationContext, if (metadata) "metadata_audit.db" else "genre_audit.db", null, 2) {
    companion object {
        private val instances = mutableMapOf<Boolean,GenreAuditStore>()
        @Synchronized fun get(context: Context, metadata: Boolean = false): GenreAuditStore =
            instances.getOrPut(metadata) { GenreAuditStore(context,metadata) }
        private const val TTL = 30L * 24 * 60 * 60 * 1000
    }
    data class Query(val artist: String, val title: String) {
        val key get() = GenreOnlinePolicy.queryKey(artist, title)
    }
    data class Cached(val tags: List<LastFmGenreTag>, val status: String, val metadata: MetadataOnlinePolicy.Evidence? = null)
    data class State(val token: String, val mode: String, val status: String, val error: String,
                     val total: Int, val done: Int, val blocked: Int) {
        fun summary() = mode + " · " + done + " / " + total + " checked · " +
            (if(status=="RUNNING" && error.isNotBlank()) "waiting" else status.lowercase(java.util.Locale.ROOT)) + (if (blocked > 0) " · " + blocked + " identity blocked" else "") +
            (if (error.isNotBlank()) "\n" + error else "")
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE state (id INTEGER PRIMARY KEY, token TEXT NOT NULL, mode TEXT NOT NULL, status TEXT NOT NULL, error TEXT NOT NULL, blocked INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE queue (id INTEGER PRIMARY KEY, qkey TEXT NOT NULL, artist TEXT NOT NULL, title TEXT NOT NULL, done INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX queue_pending ON queue(done,id)")
        db.execSQL("CREATE INDEX queue_identity ON queue(qkey)")
        db.execSQL("CREATE TABLE cache (qkey TEXT PRIMARY KEY, tags TEXT NOT NULL, status TEXT NOT NULL, time INTEGER NOT NULL, metadata TEXT NOT NULL DEFAULT '')")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion == 1 && newVersion == 2) db.execSQL("ALTER TABLE cache ADD COLUMN metadata TEXT NOT NULL DEFAULT ''")
        else error("Unknown audit database version")
    }
    private fun cv(vararg pairs: Pair<String, String>) = ContentValues().apply { pairs.forEach { put(it.first, it.second) } }
    @Synchronized fun state(): State? {
        val db = readableDatabase
        return db.rawQuery("SELECT token,mode,status,error,blocked,(SELECT COUNT(*) FROM queue),(SELECT COUNT(*) FROM queue WHERE done=1) FROM state WHERE id=1", null).use {
            if (!it.moveToFirst()) null else State(it.getString(0),it.getString(1),it.getString(2),it.getString(3),it.getInt(5),it.getInt(6),it.getInt(4))
        }
    }
    @Synchronized fun start(mode: String, queries: List<Query>, blocked: Int, fresh: Boolean): String {
        require(queries.size <= 100_000)
        val token = UUID.randomUUID().toString()
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("queue", null, null)
            db.delete("cache", "time < ?", arrayOf((System.currentTimeMillis()-TTL).toString()))
            for (q in queries) {
                db.insertOrThrow("queue", null, cv("qkey" to q.key,"artist" to q.artist,"title" to q.title))
            }
            if(fresh) db.execSQL("DELETE FROM cache WHERE qkey IN (SELECT qkey FROM queue)")
            db.execSQL("UPDATE queue SET done=1 WHERE qkey IN (SELECT qkey FROM cache)")
            db.insertWithOnConflict("state", null, cv("id" to "1","token" to token,"mode" to mode,
                "status" to "RUNNING","error" to "","blocked" to blocked.toString()), SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return token
    }
    @Synchronized fun pause() {
        writableDatabase.update("state",cv("status" to "PAUSED","error" to ""), "id=1 AND status='RUNNING'",null)
    }
    /** Discard only an inactive queue/status; completed cache stays available. */
    @Synchronized fun discardInactive(): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val deleted = db.delete("state","id=1 AND status IN ('PAUSED','FAILED','COMPLETE')",null)
            if (deleted == 1) db.delete("queue",null,null)
            db.setTransactionSuccessful()
            return deleted == 1
        } finally { db.endTransaction() }
    }
    @Synchronized fun resume(): String? {
        val token = UUID.randomUUID().toString()
        val db = writableDatabase
        db.beginTransaction()
        try {
            val n = db.update("state",cv("token" to token,"status" to "RUNNING","error" to ""),
                "id=1 AND status IN ('PAUSED','FAILED','RUNNING')",null)
            if (n == 1) {
                // A long-paused queue must not count expired evidence as done.
                db.delete("cache","time < ?",arrayOf((System.currentTimeMillis()-TTL).toString()))
                db.execSQL("UPDATE queue SET done=CASE WHEN qkey IN (SELECT qkey FROM cache) THEN 1 ELSE 0 END")
            }
            db.setTransactionSuccessful()
            return token.takeIf { n == 1 }
        } finally { db.endTransaction() }
    }
    @Synchronized fun active(token: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM state WHERE id=1 AND token=? AND status='RUNNING'",arrayOf(token)).use { it.moveToFirst() }
    @Synchronized fun next(token: String): Query? {
        if (!active(token)) return null
        return readableDatabase.rawQuery("SELECT artist,title FROM queue WHERE done=0 ORDER BY id LIMIT 1",null).use {
            if (it.moveToFirst()) Query(it.getString(0),it.getString(1)) else null
        }
    }
    @Synchronized fun retryNotice(token: String, error: String) {
        writableDatabase.update("state",cv("error" to error),"id=1 AND token=? AND status='RUNNING'",arrayOf(token))
    }
    @Synchronized fun finish(token: String, status: String, error: String = "") {
        writableDatabase.update("state",cv("status" to status,"error" to error),"id=1 AND token=? AND status='RUNNING'",arrayOf(token))
    }
    @Synchronized fun complete(token: String, query: Query, result: LastFmGenreAuditResult, metadata: MetadataOnlinePolicy.Evidence? = null): Boolean {
        if (!active(token)) return false
        val tags = JSONArray()
        result.tags.take(100).forEach { tags.put(JSONObject().put("name",it.name).put("count",it.count)) }
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict("cache",null,cv("qkey" to query.key,"tags" to tags.toString(),
                "status" to result.status,"time" to System.currentTimeMillis().toString(),"metadata" to encodeMetadata(metadata)),SQLiteDatabase.CONFLICT_REPLACE)
            db.update("queue",cv("done" to "1"),"qkey=?",arrayOf(query.key))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return true
    }
    private fun encodeMetadata(e: MetadataOnlinePolicy.Evidence?): String {
        if (e == null) return ""
        val releases = JSONArray()
        e.releases.forEach { releases.put(JSONObject().put("title",it.title).put("artist",it.artist).put("year",it.year ?: JSONObject.NULL)) }
        return JSONObject().put("title",e.title).put("artists",JSONArray(e.artists))
            .put("remixers",JSONArray(e.remixers)).put("composers",JSONArray(e.composers))
            .put("releases",releases).put("complete",e.completeReleases).toString()
    }
    private fun decodeMetadata(raw: String): MetadataOnlinePolicy.Evidence? {
        if (raw.isBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            fun list(key: String) = obj.optJSONArray(key)?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }.orEmpty()
            val rel = obj.optJSONArray("releases")
            val releases = if (rel == null) emptyList() else (0 until rel.length()).mapNotNull { i ->
                rel.optJSONObject(i)?.let { MetadataOnlinePolicy.Release(it.optString("title"),it.optString("artist"),
                    it.optInt("year",0).takeIf { y -> y > 0 }) }
            }
            MetadataOnlinePolicy.Evidence(obj.optString("title"),list("artists"),list("remixers"),list("composers"),releases,obj.optBoolean("complete"))
        }.getOrNull()
    }
    @Synchronized fun cache(): Map<String,Cached> {
        val result = mutableMapOf<String,Cached>()
        readableDatabase.rawQuery("SELECT qkey,tags,status,metadata FROM cache WHERE time>=?",arrayOf((System.currentTimeMillis()-TTL).toString())).use { c ->
            while(c.moveToNext()) {
                val arr = JSONArray(c.getString(1))
                val tags = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let {
                    LastFmGenreTag(it.optString("name"),it.optInt("count"))
                } }
                result[c.getString(0)] = Cached(tags,c.getString(2),decodeMetadata(c.getString(3)))
            }
        }
        return result
    }
}
