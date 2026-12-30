package io.github.alagga.gonesmart

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.UUID

/** Companion main thread only. No process state or response survives a trip away from Home. */
internal object ModuleRevisionCheck {
    const val ONLY = "goneSmartRevisionOnly"
    private const val LEGACY_COMMAND = "library-remixer"
    private const val EMPTY = "{}"
    private val main = Handler(Looper.getMainLooper())
    private var pending: Pending? = null

    private class Pending(val deliver: (String?) -> Unit) : Runnable {
        val token = UUID.randomUUID().toString()
        override fun run() = complete(null)
        fun complete(value: String?) {
            if (pending !== this) return
            pending = null
            main.removeCallbacks(this)
            deliver(value)
        }
    }

    fun request(context: Context, deliver: (String?) -> Unit): Runnable {
        val request = Pending(deliver)
        pending?.let { main.removeCallbacks(it) }
        pending = request
        main.postDelayed(request, 4000L)
        // Older injected builds send their revision in the initial ACK. Supply no song,
        // reject that ACK and never allow the old reader to continue. Updated hosts
        // short-circuit before the worker. Only dynamically registered receivers qualify.
        try {
            context.sendBroadcast(Intent(TagAuditLiveLibrary.REQUEST).setPackage("gonemad.gmmp")
                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(ONLY,true).putExtra("nonce",request.token)
                .putExtra("command",LEGACY_COMMAND).putExtra("writePayload",EMPTY))
        } catch (_: RuntimeException) {
            main.post(request)
        }
        return Runnable {
            main.removeCallbacks(request)
            if (pending === request) pending = null
        }
    }

    fun consume(intent: Intent): Boolean {
        val request = pending ?: return false
        if (!TagAuditTransferPolicy.matches(request.token,intent.getStringExtra("nonce"))) return false
        if (intent.getBooleanExtra("ack",false) &&
            (intent.getBooleanExtra(ONLY,false) ||
                (intent.getStringExtra("command")==LEGACY_COMMAND &&
                    intent.getStringExtra("payloadHash")==TagTestTransaction.hash(EMPTY.toByteArray())))) {
            val loaded = intent.getStringExtra("moduleRevision")
            main.post { request.complete(loaded) }
        }
        return true
    }
}
