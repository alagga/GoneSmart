package io.github.alagga.gonesmart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.PriorityQueue

/** Private database. Only the companion opens it. An indexed song needs no model inference. */
internal class AudioIndex(context: Context) : SQLiteOpenHelper(context, "audio-effnet-v1.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE vectors(path TEXT PRIMARY KEY, stamp TEXT NOT NULL, v BLOB NOT NULL, norm REAL NOT NULL)")
        onUpgrade(db, 1, 2)
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("ALTER TABLE vectors ADD COLUMN digest BLOB")
        db.execSQL("CREATE TABLE failures(path TEXT PRIMARY KEY, reason TEXT NOT NULL)")
    }

    fun contains(path: String) =
        readableDatabase.rawQuery("SELECT 1 FROM vectors WHERE path=?", arrayOf(path)).use { it.moveToFirst() }

    fun failures(): Map<String, String> = buildMap {
        readableDatabase.rawQuery("SELECT path,reason FROM failures", null).use {
            while (it.moveToNext()) put(it.getString(0), it.getString(1))
        }
    }

    fun failed(path: String, reason: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO failures VALUES (?,?)", arrayOf(path, reason))
    }

    fun unchanged(path: String, digest: ByteArray) =
        readableDatabase.rawQuery("SELECT digest FROM vectors WHERE path=?", arrayOf(path)).use {
            it.moveToFirst() && !it.isNull(0) && digest.contentEquals(it.getBlob(0))
        }

    fun stamps(): Map<String, String> = buildMap {
        readableDatabase.rawQuery("SELECT path,stamp FROM vectors", null).use {
            while (it.moveToNext()) put(it.getString(0), it.getString(1))
        }
    }

    fun save(path: String, stamp: String, vector: ByteArray, digest: ByteArray) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO vectors VALUES (?,?,?,?,?)",
            arrayOf(path, stamp, vector, AudioFeatures.norm(vector), digest))
    }

    fun remove(path: String) { writableDatabase.delete("vectors", "path=?", arrayOf(path)) }

    data class Hit(val path: String, val score: Double)

    fun neighbors(paths: List<String>, limit: Int = 40, allowed: Set<String>? = null): Map<String, List<Hit>> {
        val vectors = paths.distinct().mapNotNull { path ->
            readableDatabase.rawQuery("SELECT v FROM vectors WHERE path=?", arrayOf(path)).use {
                if (it.moveToFirst()) path to it.getBlob(0) else null
            }
        }
        if (vectors.isEmpty()) return emptyMap()
        val best = vectors.map { PriorityQueue<Hit>(compareBy { it.score }) }
        val norms = vectors.map { AudioFeatures.norm(it.second) }
        readableDatabase.rawQuery("SELECT path,v,norm FROM vectors", null).use { rows ->
            while (rows.moveToNext()) {
                val vector = rows.getBlob(1)
                val norm = rows.getDouble(2)
                if (vector.size != AudioFeatures.DIM || norm <= 0) continue
                for (i in vectors.indices) {
                    val score = AudioFeatures.dot(vectors[i].second, vector) / (norms[i] * norm)
                    val heap = best[i]
                    if (score >= 0.99999 || score <= 0 || (heap.size == limit && score <= heap.peek()!!.score)) continue
                    val path = rows.getString(0)
                    if (path == vectors[i].first || (allowed != null && path !in allowed)) continue
                    heap.add(Hit(path, score.coerceAtMost(1.0)))
                    if (heap.size > limit) heap.poll()
                }
            }
        }
        return vectors.indices.associate { vectors[it].first to best[it].sortedByDescending { hit -> hit.score } }
    }
}
