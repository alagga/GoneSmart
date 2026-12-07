package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class WrappedTransportAuthorizationTest {
    @Test fun onlyActualCompanionOrGmmpUidIsEligible() {
        val p = WrappedTransportAuthorization
        assertTrue(p.isAllowed(10001, 10001, emptyList()))
        assertTrue(p.isAllowed(10002, 10001, listOf("gonemad.gmmp")))
        assertFalse(p.isAllowed(10003, 10001, listOf("other.app")))
        assertFalse(p.isAllowed(10003, 10001, listOf("gonemad.gmmp.fake")))
        assertFalse(p.isAllowed(10003, 10001, emptyList()))
        assertFalse(p.isAllowed(-1, 10001, listOf("gonemad.gmmp")))
    }

    @Test fun rendezvousIsNotADataTransaction() {
        val p = WrappedTransportAuthorization
        for (method in listOf("status", "begin", "append", "finish")) {
            assertTrue(p.isDataMethod(method))
        }
        for (method in listOf("", "connect-binder-v1", "delete", "query", "STATUS")) {
            assertFalse(p.isDataMethod(method))
        }
    }
}
