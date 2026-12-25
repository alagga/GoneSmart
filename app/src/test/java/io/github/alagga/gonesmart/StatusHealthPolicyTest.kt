package io.github.alagga.gonesmart

import org.junit.Assert.assertEquals
import org.junit.Test

class StatusHealthPolicyTest {
    @Test
    fun gmmpUsesRedAmberGreenLifecycle() {
        val current = StatusHealthPolicy.Revision.CURRENT
        val restart = StatusHealthPolicy.Revision.RESTART
        assertEquals(StatusHealthPolicy.Tone.RED, StatusHealthPolicy.gmmp(false, false, current))
        assertEquals(StatusHealthPolicy.Tone.AMBER, StatusHealthPolicy.gmmp(true, false, restart))
        assertEquals(StatusHealthPolicy.Tone.GREEN, StatusHealthPolicy.gmmp(true, true, current))
        assertEquals(StatusHealthPolicy.Tone.RED, StatusHealthPolicy.gmmp(true, true, restart))
        for (state in listOf(StatusHealthPolicy.Revision.UNKNOWN, StatusHealthPolicy.Revision.CHECKING))
            assertEquals(StatusHealthPolicy.Tone.AMBER, StatusHealthPolicy.gmmp(true, true, state))
    }

    @Test
    fun onlyAConfirmedBuildMismatchRequiresRestart() {
        val installed = "86c14c96bb63"
        assertEquals(StatusHealthPolicy.Revision.CURRENT,StatusHealthPolicy.revision(installed,installed))
        assertEquals(StatusHealthPolicy.Revision.RESTART,StatusHealthPolicy.revision(installed,"b0c7001faeba"))
        for (missing in listOf(null,"","unknown","0.5.1","86c14c9","invalid-revision")) {
            assertEquals(StatusHealthPolicy.Revision.UNKNOWN,StatusHealthPolicy.revision(installed,missing))
        }
        assertEquals(StatusHealthPolicy.Revision.UNKNOWN,StatusHealthPolicy.revision("unknown",installed))
        val dirty = installed+"-dirty"
        assertEquals(StatusHealthPolicy.Revision.UNKNOWN,StatusHealthPolicy.revision(dirty,dirty))
    }

    @Test
    fun frameworkDistinguishesMissingUnsupportedAndSupported() {
        assertEquals(StatusHealthPolicy.Tone.RED, StatusHealthPolicy.framework(false, null))
        assertEquals(StatusHealthPolicy.Tone.AMBER, StatusHealthPolicy.framework(true, 100))
        assertEquals(StatusHealthPolicy.Tone.GREEN, StatusHealthPolicy.framework(true, 101))
        assertEquals(StatusHealthPolicy.Tone.GREEN, StatusHealthPolicy.framework(true, 102))
        assertEquals(StatusHealthPolicy.Tone.AMBER, StatusHealthPolicy.framework(true, 103))
    }

    @Test
    fun runtimeAndCompatibilityUseIndependentHealth() {
        assertEquals(
            StatusHealthPolicy.Tone.GREEN,
            StatusHealthPolicy.runtime(true, true, true, true, GoneSmartRuntimeContract.MODE_SMART)
        )
        assertEquals(
            StatusHealthPolicy.Tone.GREEN,
            StatusHealthPolicy.runtime(true, true, true, true, GoneSmartRuntimeContract.MODE_NONE)
        )
        assertEquals(
            StatusHealthPolicy.Tone.AMBER,
            StatusHealthPolicy.runtime(true, true, true, true, GoneSmartRuntimeContract.MODE_FALLBACK)
        )
        assertEquals(
            StatusHealthPolicy.Tone.RED,
            StatusHealthPolicy.runtime(true, true, true, true, GoneSmartRuntimeContract.MODE_STOPPED)
        )
        assertEquals(
            StatusHealthPolicy.Tone.GREEN,
            StatusHealthPolicy.compatibility(GmmpCompatibilityPolicy.State.TESTED)
        )
        assertEquals(
            StatusHealthPolicy.Tone.AMBER,
            StatusHealthPolicy.compatibility(GmmpCompatibilityPolicy.State.UNTESTED)
        )
        assertEquals(
            StatusHealthPolicy.Tone.RED,
            StatusHealthPolicy.compatibility(GmmpCompatibilityPolicy.State.UNKNOWN)
        )
    }

    @Test
    fun overallUsesMostSevereChildTone() {
        assertEquals(
            StatusHealthPolicy.Tone.GREEN,
            StatusHealthPolicy.overall(
                StatusHealthPolicy.Tone.GREEN,
                StatusHealthPolicy.Tone.GREEN
            )
        )
        assertEquals(
            StatusHealthPolicy.Tone.AMBER,
            StatusHealthPolicy.overall(
                StatusHealthPolicy.Tone.GREEN,
                StatusHealthPolicy.Tone.AMBER,
                StatusHealthPolicy.Tone.GREEN
            )
        )
        assertEquals(
            StatusHealthPolicy.Tone.RED,
            StatusHealthPolicy.overall(
                StatusHealthPolicy.Tone.AMBER,
                StatusHealthPolicy.Tone.RED,
                StatusHealthPolicy.Tone.GREEN
            )
        )
    }
}
