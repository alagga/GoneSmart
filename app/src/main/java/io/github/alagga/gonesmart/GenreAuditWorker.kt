package io.github.alagga.gonesmart

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/** Explicit user-consented persistent chunks; no activity or playback dependency. */
class GenreAuditWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    companion object {
        private const val NAME = "gonesmart_genre_audit"
        private fun name(metadata: Boolean) = if (metadata) "gonesmart_metadata_audit" else NAME
        private fun request(token: String, metadata: Boolean) = OneTimeWorkRequest.Builder(GenreAuditWorker::class.java)
            .setInputData(workDataOf("token" to token,"metadata" to metadata))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        internal fun schedule(context: Context, token: String, metadata: Boolean = false) =
            WorkManager.getInstance(context).enqueueUniqueWork(name(metadata),ExistingWorkPolicy.REPLACE,request(token,metadata))
        internal fun pause(context: Context, metadata: Boolean = false) {
            GenreAuditStore.get(context,metadata).pause()
            WorkManager.getInstance(context).cancelUniqueWork(name(metadata))
        }
    }
    override fun doWork(): Result {
        val token = inputData.getString("token") ?: return Result.failure()
        val metadata = inputData.getBoolean("metadata",false)
        val store = GenreAuditStore.get(applicationContext,metadata)
        val label = if (metadata) "MusicBrainz" else "Last.fm"
        val state = store.state()
        if (!store.active(token)) {
            Log.i("GoneSmart","OnlineAudit | "+label+" skipped: stale or inactive queue; state="+state?.status)
            return Result.success()
        }
        Log.i("GoneSmart","OnlineAudit | "+label+" chunk start; done="+state?.done+" / "+state?.total+"; attempt="+runAttemptCount)
        val provider = LastFmClient(BuildConfig.LASTFM_API_KEY)
        val musicBrainz = MusicBrainzAuditClient()
        if (!metadata && !provider.isConfigured()) {
            val reason = "Last.fm API key not configured"
            store.finish(token,"FAILED",reason)
            Log.w("GoneSmart","OnlineAudit | "+reason)
            return Result.failure(workDataOf("reason" to reason))
        }
        val start = SystemClock.elapsedRealtime()
        var completed = 0
        while (!isStopped && store.active(token) && completed < 100 &&
            SystemClock.elapsedRealtime() - start < 7 * 60_000L) {
            val query = store.next(token)
            if (query == null) {
                store.finish(token,"COMPLETE")
                Log.i("GoneSmart","OnlineAudit | "+label+" complete; checked="+store.state()?.done)
                return Result.success()
            }
            try {
                val mb = if (metadata) musicBrainz.lookup(query.artist,query.title) else null
                val result = if (mb != null) LastFmGenreAuditResult(emptyList(),mb.status) else
                    provider.getTrackGenreAuditResult(query.artist,query.title)
                if (isStopped || !store.complete(token,query,result,mb?.evidence)) return Result.success()
                if (completed == 0) store.retryNotice(token,"")
                completed++
                Thread.sleep(1100)
            } catch (_: InterruptedException) {
                return Result.retry()
            } catch (e: Exception) {
                if (isStopped) return Result.retry()
                val reason = if (metadata) musicBrainz.failure(e) else provider.genreAuditFailure(e)
                val temporary = reason.endsWith("HTTP 429") || reason.endsWith("HTTP 408") ||
                    reason.matches(Regex("(Last.fm|MusicBrainz) HTTP 5[0-9][0-9]")) ||
                    reason in setOf("Last.fm API error 8","Last.fm API error 11","Last.fm API error 16","Last.fm API error 29") ||
                    reason.endsWith("request timed out") || reason.endsWith("host could not be reached") ||
                    reason.endsWith("network connection failed")
                Log.w("GoneSmart","OnlineAudit | "+label+" failed after "+completed+" queries; "+reason+"; attempt="+runAttemptCount)
                if (temporary && runAttemptCount < 5) {
                    store.retryNotice(token,reason + " · automatic retry scheduled")
                    return Result.retry()
                }
                store.finish(token,"FAILED",reason)
                return Result.failure(workDataOf("reason" to reason))
            }
        }
        if (isStopped) return Result.retry()
        if (!store.active(token)) return Result.success()
        if (store.next(token) == null) {
            store.finish(token,"COMPLETE")
            Log.i("GoneSmart","OnlineAudit | "+label+" complete; checked="+store.state()?.done)
            return Result.success()
        }
        // Persist successor before completing this chunk, so process death
        // cannot lose the remaining queue. Token fences stale workers.
        return try {
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(name(metadata),
                ExistingWorkPolicy.APPEND_OR_REPLACE,request(token,metadata)).result.get(15,TimeUnit.SECONDS)
            Log.i("GoneSmart","OnlineAudit | "+label+" chunk complete; "+completed+" requests; continuation queued")
            Result.success()
        } catch (_: Exception) {
            store.retryNotice(token,"Could not schedule next chunk; retrying")
            Log.w("GoneSmart","OnlineAudit | "+label+" continuation scheduling failed")
            Result.retry()
        }
    }
}
