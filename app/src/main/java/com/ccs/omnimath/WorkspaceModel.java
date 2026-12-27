package com.ccs.omnimath;

import androidx.lifecycle.ViewModel;

/** What has to outlive the activity when the screen rotates but not the app itself. */
public final class WorkspaceModel extends ViewModel {
    final UndoHistory history = new UndoHistory();
}
