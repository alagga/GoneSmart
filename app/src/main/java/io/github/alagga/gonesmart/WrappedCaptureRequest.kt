package io.github.alagga.gonesmart

import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Request an immediate best-effort refresh from an already-running GMMP.
 * Delivery is package-scoped; the module handles it on the native reader
 * and only persists via the existing bounded companion transport.
 */
internal object WrappedCaptureRequest {
    private const val TAG = "GoneSmartWrapped"
    private const val GMMP = "gonemad.gmmp"
    private const val ACTION =
        "io.github.alagga.gonesmart.action.REQUEST_WRAPPED_SNAPSHOT"
    private var lastRequestedElapsed = 0L

    @Synchronized
    fun send(context: Context) {
        // The initial device log showed quick repeated empty-state requests.
        // One request is enough for the native collector; avoid duplicate
        // broadcasts if the user taps "Check again" rapidly.
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastRequestedElapsed != 0L && now - lastRequestedElapsed < 15_000L) return
        lastRequestedElapsed = now
        runCatching {
            context.applicationContext.sendBroadcast(
                Intent(ACTION).setPackage(GMMP)
            )
            Log.i(TAG, "Requested missing Wrapped snapshot from running GMMP")
        }.onFailure {
            Log.w(TAG, "Could not request Wrapped snapshot from GMMP", it)
        }
    }
}
