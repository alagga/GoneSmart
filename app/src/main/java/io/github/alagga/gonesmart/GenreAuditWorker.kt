package io.github.alagga.gonesmart

import android.content.Context
import android.os.SystemClock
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
        private fun request(token: String) = OneTimeWorkRequest.Builder(GenreAuditWorker::class.java)
            .setInputData(workDataOf("token" to token))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        internal fun schedule(context: Context, token: String) {
            WorkManager.getInstance(context).enqueueUniqueWork(NAME,ExistingWorkPolicy.REPLACE,request(token))
        }
        internal fun pause(context: Context) {
            GenreAuditStore.get(context).pause()
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
    override fun doWork(): Result {
        val token = inputData.getString("token") ?: return Result.failure()
        val store = GenreAuditStore.get(applicationContext)
        if (!store.active(token)) return Result.success()
        val provider = LastFmClient(BuildConfig.LASTFM_API_KEY)
        val start = SystemClock.elapsedRealtime()
        var completed = 0
        while (!isStopped && store.active(token) && completed < 100 &&
            SystemClock.elapsedRealtime() - start < 7 * 60_000L) {
            val query = store.next(token)
            if (query == null) {
                store.finish(token,"COMPLETE")
                return Result.success()
            }
            try {
                val result = provider.getTrackGenreAuditResult(query.artist,query.title)
                if (isStopped || !store.complete(token,query,result)) return Result.success()
                if (completed == 0) store.retryNotice(token,"")
                completed++
                Thread.sleep(1100)
            } catch (_: InterruptedException) {
                return Result.retry()
            } catch (e: Exception) {
                if (isStopped) return Result.retry()
                val reason = provider.genreAuditFailure(e)
                val temporary = reason == "Last.fm HTTP 429" ||
                    reason.matches(Regex("Last.fm HTTP 5[0-9][0-9]")) ||
                    reason in setOf("Last.fm API error 11","Last.fm API error 16","Last.fm API error 29",
                        "Last.fm request timed out","Last.fm host could not be reached","Last.fm network connection failed")
                if (temporary && runAttemptCount < 5) {
                    store.retryNotice(token,reason + " · automatic retry scheduled")
                    return Result.retry()
                }
                store.finish(token,"FAILED",reason)
                return Result.success()
            }
        }
        if (isStopped) return Result.retry()
        if (!store.active(token)) return Result.success()
        if (store.next(token) == null) {
            store.finish(token,"COMPLETE")
            return Result.success()
        }
        // Persist successor before completing this chunk, so process death
        // cannot lose the remaining queue. Token fences stale workers.
        return try {
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,request(token)).result.get(15,TimeUnit.SECONDS)
            Result.success()
        } catch (_: Exception) { Result.retry() }
    }
}
