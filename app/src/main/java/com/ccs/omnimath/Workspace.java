package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import java.util.List;

/** What the controllers need to know about the screen they work for. */
interface Workspace {

    /** The functions that are switched on and not empty. */
    @NonNull
    List<Expression> visibleExpressions();

    /** What the functions define for each other, including those that are switched off. */
    @NonNull
    ProjectDefinitions definitions();

    /** Current slider values, {@code a} first. The array is a copy. */
    @NonNull
    double[] parameterValues();

    /** The letters with a slider on screen; bit 0 is {@code a}. */
    int shownParameters();

    boolean usesDegrees();

    void showMessage(@StringRes int message, @NonNull Object... arguments);

    void showError(@NonNull Throwable error);
}
