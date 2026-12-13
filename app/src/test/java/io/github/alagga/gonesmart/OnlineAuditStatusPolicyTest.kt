package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class OnlineAuditStatusPolicyTest {
    @Test fun onlyActiveJobsDisplayInlineProgress() {
        for (status in listOf(null,"FAILED","PAUSED","COMPLETE")) {
            assertFalse(OnlineAuditStatusPolicy.showInline(status))
            assertFalse(OnlineAuditStatusPolicy.showBar(status,16109))
        }
        assertTrue(OnlineAuditStatusPolicy.showInline("RUNNING"))
        assertTrue(OnlineAuditStatusPolicy.showBar("RUNNING",16109))
        assertFalse(OnlineAuditStatusPolicy.showBar("RUNNING",0))
    }
    @Test fun discardDoesNotApplyToActiveJobs() {
        assertFalse(OnlineAuditStatusPolicy.canDiscard("RUNNING"))
        assertFalse(OnlineAuditStatusPolicy.canDiscard(null))
        for (status in listOf("FAILED","PAUSED","COMPLETE")) assertTrue(OnlineAuditStatusPolicy.canDiscard(status))
    }
}
