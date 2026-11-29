package io.github.alagga.gonesmart

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistNewFolderMenuPolicyTest {
    @Test fun pendingForegroundIsVisibleButDisabled() {
        assertEquals(PlaylistNewFolderMenuPolicy.State(true, false),
            PlaylistNewFolderMenuPolicy.state(true, true, false, false, true))
    }
    @Test fun verifiedWritableFolderIsEnabled() {
        assertEquals(PlaylistNewFolderMenuPolicy.State(true, true),
            PlaylistNewFolderMenuPolicy.state(true, true, true, true, false))
    }
    @Test fun virtualOrOffscreenOrDisabledIsHidden() {
        val hidden = PlaylistNewFolderMenuPolicy.State(false, false)
        assertEquals(hidden, PlaylistNewFolderMenuPolicy.state(true, true, true, false, false))
        assertEquals(hidden, PlaylistNewFolderMenuPolicy.state(true, true, false, false, false))
        assertEquals(hidden, PlaylistNewFolderMenuPolicy.state(false, true, true, true, false))
        assertEquals(hidden, PlaylistNewFolderMenuPolicy.state(true, false, true, true, false))
    }
}
