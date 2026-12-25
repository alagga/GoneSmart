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
        fun retireMetadata(context:Context) {
            OnlineAuditNotification.clear(context,true)
            WorkManager.getInstance(context).cancelUniqueWork("gonesmart_metadata_audit")
        }
        private fun request(token:String) = OneTimeWorkRequest.Builder(GenreAuditWorker::class.java)
            .setInputData(workDataOf("token" to token))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        internal fun schedule(context: Context, token: String): androidx.work.Operation {
            val result = WorkManager.getInstance(context).enqueueUniqueWork(NAME,ExistingWorkPolicy.REPLACE,request(token))
            OnlineAuditNotification.update(context,false)
            return result
        }
        internal fun control(context:Context,metadata:Boolean,token:String,command:String) {
            if(metadata) { retireMetadata(context); return }
            val store=GenreAuditStore.get(context)
            synchronized(store) {
                val current=store.state() ?: return
                if(current.token!=token || command !in OnlineAuditStatusPolicy.controls(current.status)) return
                when(command) {
                    "Resume" -> {
                        val next=store.resume() ?: return
                        WorkManager.getInstance(context).enqueueUniqueWork(NAME,ExistingWorkPolicy.REPLACE,request(next))
                    }
                    "Pause","Cancel" -> {
                        store.pause()
                        if(command=="Cancel") store.discardInactive()
                        WorkManager.getInstance(context).cancelUniqueWork(NAME)
                    }
                }
            }
            if(store.state()==null) OnlineAuditNotification.clear(context,metadata)
            else OnlineAuditNotification.update(context,metadata)
        }
    }
    override fun doWork(): Result {
        val token = inputData.getString("token") ?: return Result.failure()
        if(inputData.getBoolean("metadata",false)) {
            OnlineAuditNotification.clear(applicationContext,true)
            return Result.success()
        }
        val store = GenreAuditStore.get(applicationContext)
        val label = "Last.fm"
        fun notifyProgress() = OnlineAuditNotification.update(applicationContext,false)
        val state = store.state()
        if (!store.active(token)) {
            Log.i("GoneSmart","OnlineAudit | "+label+" skipped: stale or inactive queue; state="+state?.status)
            return Result.success()
        }
        notifyProgress()
        Log.i("GoneSmart","OnlineAudit | "+label+" chunk start; done="+state?.done+" / "+state?.total+"; attempt="+runAttemptCount)
        val provider = LastFmClient(BuildConfig.LASTFM_API_KEY)
        if (!provider.isConfigured()) {
            val reason = "Last.fm API key not configured"
            store.finish(token,"FAILED",reason)
            notifyProgress()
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
            notifyProgress()
                Log.i("GoneSmart","OnlineAudit | "+label+" complete; checked="+store.state()?.done)
                return Result.success()
            }
            try {
                val result = provider.getTrackGenreAuditResult(query.artist,query.title)
                if (isStopped || !store.complete(token,query,result)) return Result.success()
                if (completed == 0) store.retryNotice(token,"")
                completed++
                if (completed == 1 || completed % 10 == 0) notifyProgress()
                Thread.sleep(1100)
            } catch (_: InterruptedException) {
                return Result.retry()
            } catch (e: Exception) {
                if (isStopped) return Result.retry()
                val reason = provider.genreAuditFailure(e)
                val temporary = reason.endsWith("HTTP 429") || reason.endsWith("HTTP 408") ||
                    reason.matches(Regex("Last[.]fm HTTP 5[0-9][0-9]")) ||
                    reason in setOf("Last.fm API error 8","Last.fm API error 11","Last.fm API error 16","Last.fm API error 29") ||
                    reason.endsWith("request timed out") || reason.endsWith("host could not be reached") ||
                    reason.endsWith("network connection failed")
                Log.w("GoneSmart","OnlineAudit | "+label+" failed after "+completed+" queries; "+reason+"; attempt="+runAttemptCount)
                val notice="Waiting for $label. Will retry automatically."
                if (temporary && runAttemptCount < 5) {
                    store.retryNotice(token,notice)
                    notifyProgress()
                    return Result.retry()
                }
                store.finish(token,"FAILED",reason)
                notifyProgress()
                return Result.failure(workDataOf("reason" to reason))
            }
        }
        if (isStopped) return Result.retry()
        if (!store.active(token)) return Result.success()
        if (store.next(token) == null) {
            store.finish(token,"COMPLETE")
            notifyProgress()
            Log.i("GoneSmart","OnlineAudit | "+label+" complete; checked="+store.state()?.done)
            return Result.success()
        }
        // Persist successor before completing this chunk, so process death
        // cannot lose the remaining queue. Token fences stale workers.
        return try {
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,request(token)).result.get(15,TimeUnit.SECONDS)
            notifyProgress()
            Log.i("GoneSmart","OnlineAudit | "+label+" chunk complete; "+completed+" requests; continuation queued")
            Result.success()
        } catch (_: Exception) {
            store.retryNotice(token,"Could not schedule next chunk; retrying")
            notifyProgress()
            Log.w("GoneSmart","OnlineAudit | "+label+" continuation scheduling failed")
            Result.retry()
        }
    }
}
