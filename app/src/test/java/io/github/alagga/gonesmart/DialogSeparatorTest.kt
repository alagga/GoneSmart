package io.github.alagga.gonesmart

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogSeparatorTest {
    @Test fun threeItemsHaveTwoInternalLinesAndNoOuterLines() {
        // Unequal heights represent a wrapped label, including at large font scales.
        assertFalse(isDialogRowGap(-2, 0, 48, 132))
        assertTrue(isDialogRowGap(48, 50, 48, 132))
        assertTrue(isDialogRowGap(130, 132, 48, 132))
        assertFalse(isDialogRowGap(180, 182, 48, 132))
    }

    @Test fun singleItemHasNoSeparatorEvenWithBottomPadding() {
        assertFalse(isDialogRowGap(48, 49, 48, 0))
        assertFalse(isDialogRowGap(-1, 0, 48, 0))
    }

    @Test fun scrollingKeepsTheGapBetweenPartiallyVisibleRows() {
        assertTrue(isDialogRowGap(17, 18, 17, 18))
        assertFalse(isDialogRowGap(78, 79, 17, 18))
    }
}
