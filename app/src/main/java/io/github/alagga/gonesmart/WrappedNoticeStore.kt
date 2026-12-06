package io.github.alagga.gonesmart

import android.content.Context

/**
 * Small, persistent discovery hint. Only a newly *available* completed month
 * or year gets a NEW badge. Opening Wrapped acknowledges it. No polling or
 * background activity: the snapshot-commit path updates the hint.
 */
internal object WrappedNoticeStore {
    private const val PREFS = "gonesmart_wrapped_notice"
    private const val KEY_NEW = "new_period"
    private const val KEY_LABEL = "new_label"
    private const val KEY_VIEWED = "viewed_period"

    internal data class Notice(val key: String, val label: String)

    fun onSnapshotSaved(context: Context, store: WrappedSnapshotStore) {
        val latest = store.latest() ?: return
        val newest = WrappedSnapshotPolicy.periods(store.monthly(), latest)
            .filter { it.key.startsWith("month:") || it.key.startsWith("year:") }
            .maxWithOrNull(
                compareBy<WrappedPeriod> { it.end.capturedAt }
                    .thenBy { if (it.key.startsWith("year:")) 1 else 0 }
            )
            ?: return
        val label = if (newest.key.startsWith("year:")) {
            "${newest.label} Wrapped is ready"
        } else {
            "${newest.label} Wrapped is ready"
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_NEW, newest.key)
            .putString(KEY_LABEL, label)
            .apply()
    }

    fun pending(context: Context): Notice? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = prefs.getString(KEY_NEW, null) ?: return null
        if (key == prefs.getString(KEY_VIEWED, null)) return null
        return Notice(key, prefs.getString(KEY_LABEL, "New Wrapped available")
            ?: "New Wrapped available")
    }

    fun markViewed(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = prefs.getString(KEY_NEW, null) ?: return
        prefs.edit().putString(KEY_VIEWED, key).apply()
    }
}
