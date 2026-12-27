package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;

/** Undo and redo steps. States are opaque strings, so the history knows nothing about views. */
final class UndoHistory {

    static final int LIMIT = 50;
    /** Typing in one place without a longer pause is a single step. */
    static final long MERGE_WINDOW_MS = 1_500L;

    static final class Step {
        final String before;
        final String after;
        /** The strings describe the whole project rather than only the list of functions. */
        final boolean wholeProject;
        @Nullable private final String mergeKey;
        private final long time;

        private Step(String before, String after, boolean wholeProject,
                     @Nullable String mergeKey, long time) {
            this.before = before;
            this.after = after;
            this.wholeProject = wholeProject;
            this.mergeKey = mergeKey;
            this.time = time;
        }
    }

    private final Deque<Step> undo = new ArrayDeque<>();
    private final Deque<Step> redo = new ArrayDeque<>();

    void recordProject(@NonNull String before, @NonNull String after) {
        push(new Step(before, after, true, null, 0L));
    }

    /**
     * Records a change of the functions. Changes with the same non-null key that follow each
     * other closely are merged.
     */
    void recordFunctions(
            @NonNull String before, @NonNull String after, @Nullable String mergeKey,
            long time) {
        if (before.equals(after)) return;
        Step last = undo.peek();
        if (last != null && redo.isEmpty() && mergeKey != null && mergeKey.equals(last.mergeKey)
                && time - last.time <= MERGE_WINDOW_MS && last.after.equals(before)) {
            undo.pop();
            if (last.before.equals(after)) return;
            before = last.before;
        }
        push(new Step(before, after, false, mergeKey, time));
    }

    private void push(Step step) {
        undo.push(step);
        redo.clear();
        if (undo.size() > LIMIT) undo.removeLast();
    }

    boolean canUndo() {
        return !undo.isEmpty();
    }

    boolean canRedo() {
        return !redo.isEmpty();
    }

    /** The step to take back; the caller restores its {@code before}. */
    @Nullable
    Step undo() {
        Step step = undo.poll();
        if (step != null) redo.push(step);
        return step;
    }

    /** The step to repeat; the caller restores its {@code after}. */
    @Nullable
    Step redo() {
        Step step = redo.poll();
        if (step != null) undo.push(step);
        return step;
    }
}
