package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditTransferPolicyTest {
    @Test fun onlyActiveCapabilityMatches() {
        val active = java.util.UUID.randomUUID().toString()
        assertTrue(TagAuditTransferPolicy.validNonce(active))
        assertTrue(TagAuditTransferPolicy.matches(active, active))
        assertFalse(TagAuditTransferPolicy.matches(active, java.util.UUID.randomUUID().toString()))
        assertFalse(TagAuditTransferPolicy.matches(active, null))
        assertFalse(TagAuditTransferPolicy.matches(active, ""))
        assertFalse(TagAuditTransferPolicy.matches(active, active + " "))
        assertFalse(TagAuditTransferPolicy.validNonce("00000000-0000-0000-0000-000000000000"))
    }
}
