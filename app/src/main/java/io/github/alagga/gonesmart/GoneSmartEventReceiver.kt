package io.github.alagga.gonesmart

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class GoneSmartEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AudioLookup.IMPORT) {
            if (GoneSmartSettingsRepository(context).acceptsDashboard(intent.getStringExtra(DetailedMatchHistory.TOKEN_KEY))
            ) {
                TagImportWorker.schedule(context)
                if(!AudioScanWorker.enabled(context)) return
                android.util.Log.i("GoneSmart", "LOCAL AUDIO | GMMP import finished, scheduling missing songs")
                AudioScanWorker.schedule(context.applicationContext, missing = true, automatic = true)
            }
            return
        }
        if (intent.action == AudioLookup.ACTION) {
            AudioLookup.receive(context, intent, goAsync())
            return
        }
        if (intent.action == ProviderDashboard.ACTION) return ProviderDashboard.receive(context, intent)
        if (intent.action == DetailedMatchHistory.ACTION_APPEND) {
            DetailedMatchHistory.receive(context, intent, goAsync())
            return
        }
        if (intent.action ==
            GoneSmartRuntimeContract.ACTION_ENABLE_SMART_DJ_FOR_MIX
        ) {
            (context.applicationContext as? GoneSmartApplication)
                ?.enableSmartDjFromMix()
            return
        }
        if (intent.action != GoneSmartRuntimeContract.ACTION_RUNTIME_EVENT) {
            return
        }

        val mode = intent.getStringExtra(GoneSmartRuntimeContract.EXTRA_MODE)
            ?: GoneSmartRuntimeContract.MODE_NONE
        val message = intent.getStringExtra(GoneSmartRuntimeContract.EXTRA_MESSAGE)
            ?: return
        val appendEvent = intent.getBooleanExtra(
            GoneSmartRuntimeContract.EXTRA_EVENT,
            true
        )

        GoneSmartEventStore.record(
            context = context,
            mode = mode,
            message = message,
            appendEvent = appendEvent,
            eventOnly = intent.getBooleanExtra(
                GoneSmartRuntimeContract.EXTRA_EVENT_ONLY,
                false
            ),
            category = intent.getStringExtra(
                GoneSmartRuntimeContract.EXTRA_CATEGORY
            )
        )
    }
}
