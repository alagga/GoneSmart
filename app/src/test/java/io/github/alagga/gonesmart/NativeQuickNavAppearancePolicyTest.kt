package io.github.alagga.gonesmart

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeQuickNavAppearancePolicyTest {
    private fun transition(old: List<String>, next: List<String>,
        animate: Boolean = true): NativeQuickNavAppearancePolicy.Transition {
        val plan = NativeQuickNavDiff.between(old, next)
        return NativeQuickNavAppearancePolicy.select(
            plan.retainedItems, plan.isForward, animate
        )
    }

    @Test fun firstFolderAppearsAsCompleteHeader() {
        assertEquals(NativeQuickNavAppearancePolicy.Transition.ROOT_APPEAR,
            transition(emptyList(), listOf("root", "first")))
    }

    @Test fun everyNestedForwardUsesOriginalNativeDiff() {
        for (path in listOf(listOf("root", "first"), listOf("root", "first", "second"))) {
            assertEquals(NativeQuickNavAppearancePolicy.Transition.NATIVE_DIFF,
                transition(path, path + "child"))
        }
    }

    @Test fun restoredPathBackAndUnchangedPathDoNotInventAppearance() {
        assertEquals(NativeQuickNavAppearancePolicy.Transition.NATIVE_DIFF,
            transition(emptyList(), listOf("root", "first"), animate = false))
        assertEquals(NativeQuickNavAppearancePolicy.Transition.NATIVE_DIFF,
            transition(listOf("root", "first", "second"), listOf("root", "first")))
        assertEquals(NativeQuickNavAppearancePolicy.Transition.NATIVE_DIFF,
            transition(listOf("root", "first"), listOf("root", "first")))
    }
}
