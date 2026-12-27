package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

/** A problem the user can fix, described by a string resource. */
final class UserException extends IllegalArgumentException {

    @StringRes private final int messageId;
    private final Object[] arguments;

    UserException(@StringRes int messageId, @NonNull Object... arguments) {
        super("User-facing error " + messageId);
        this.messageId = messageId;
        this.arguments = arguments;
    }

    @StringRes
    int getMessageId() {
        return messageId;
    }

    @NonNull
    Object[] getArguments() {
        return arguments;
    }
}
