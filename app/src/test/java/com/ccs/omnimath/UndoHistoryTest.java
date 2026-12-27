package com.ccs.omnimath;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UndoHistoryTest {

    private final UndoHistory history = new UndoHistory();

    @Test
    public void stepsAreTakenBackAndRepeated() {
        history.recordFunctions("a", "b", null, 0);
        history.recordFunctions("b", "c", null, 1);
        assertEquals("b", history.undo().before);
        assertEquals("a", history.undo().before);
        assertNull(history.undo());
        assertEquals("b", history.redo().after);
        assertEquals("c", history.redo().after);
        assertFalse(history.canRedo());
    }

    @Test
    public void typingWithoutAPauseIsOneStep() {
        history.recordFunctions("", "s", "row 0", 0);
        history.recordFunctions("s", "si", "row 0", 1_000);
        history.recordFunctions("si", "sin", "row 0", 2_000);
        assertEquals("", history.undo().before);
        assertFalse(history.canUndo());
    }

    @Test
    public void pausesOtherRowsAndUndoStartNewSteps() {
        history.recordFunctions("", "s", "row 0", 0);
        history.recordFunctions("s", "si", "row 0", 5_000);
        history.recordFunctions("si", "si;x", "row 1", 5_100);
        assertEquals("si", history.undo().before);
        assertEquals("s", history.undo().before);
        // The redo steps are gone and the new text does not merge into an older step.
        history.recordFunctions("s", "so", "row 0", 5_200);
        assertFalse(history.canRedo());
        assertEquals("s", history.undo().before);
        assertEquals("", history.undo().before);
    }

    @Test
    public void typingAndDeletingLeavesNoStep() {
        history.recordFunctions("a", "ab", "row 0", 0);
        history.recordFunctions("ab", "a", "row 0", 100);
        assertFalse(history.canUndo());
        history.recordFunctions("a", "a", null, 200);
        assertFalse(history.canUndo());
    }

    @Test
    public void projectsAreWholeStepsAndTheHistoryIsLimited() {
        history.recordProject("old", "new");
        assertTrue(history.undo().wholeProject);
        for (int i = 0; i < 2 * UndoHistory.LIMIT; ++i) {
            history.recordFunctions("" + i, "" + (i + 1), null, i);
        }
        int steps = 0;
        while (history.undo() != null) ++steps;
        assertEquals(UndoHistory.LIMIT, steps);
    }
}
