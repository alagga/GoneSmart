package io.github.alagga.gonesmart

internal object PlaylistNewFolderMenuPolicy {
    data class State(val visible: Boolean, val enabled: Boolean)
    fun state(foldersEnabled: Boolean, creatorReady: Boolean,
        browserReady: Boolean, writablePhysicalFolder: Boolean,
        pendingForeground: Boolean): State {
        if (!foldersEnabled || !creatorReady) return State(false, false)
        if (browserReady) return State(writablePhysicalFolder, writablePhysicalFolder)
        // Avoid disappearing while the verified list is being prepared,
        // but never dispatch into an unknown/unwritable destination.
        return State(pendingForeground, false)
    }
}
