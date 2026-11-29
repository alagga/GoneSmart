package io.github.alagga.gonesmart

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeQuickNavAppearancePolicyTest {
    private fun transition(old: List<String>, next: List<String>,
        animate: Boolean = true, smart: Boolean = false): NativeQuickNavAppearancePolicy.Transition {
        val plan = NativeQuickNavDiff.between(old, next)
        return NativeQuickNavAppearancePolicy.select(
            plan.retainedItems, plan.isForward, animate, smart
        )
    }

    @Test fun firstFolderAppearsAsCompleteHeaderInBothTabs() {
        for (smart in listOf(false, true)) {
            assertEquals(NativeQuickNavAppearancePolicy.Transition.ROOT_APPEAR,
                transition(emptyList(), listOf("root", "first"), smart = smart))
        }
    }

    @Test fun smartSecondAndThirdDepthUseSameNativeAnimationLayout() {
        for (path in listOf(listOf("root", "first"), listOf("root", "first", "second"))) {
            assertEquals(NativeQuickNavAppearancePolicy.Transition.ISOLATED_FORWARD,
                transition(path, path + "child", smart = true))
            assertEquals(NativeQuickNavAppearancePolicy.Transition.NATIVE_DIFF,
                transition(path, path + "child"))
        }
    }

    @Test fun restoredPathBackAndUnchangedPathDoNotInventAppearance() {
        assertEquals(NativeQuickNavAppearancePolicy.Transition.NATIVE_DIFF,
            transition(emptyList(), listOf("root", "first"), animate = false, smart = true))
        assertEquals(NativeQuickNavAppearancePolicy.Transition.NATIVE_DIFF,
            transition(listOf("root", "first", "second"), listOf("root", "first"), smart = true))
        assertEquals(NativeQuickNavAppearancePolicy.Transition.NATIVE_DIFF,
            transition(listOf("root", "first"), listOf("root", "first"), smart = true))
    }
}
