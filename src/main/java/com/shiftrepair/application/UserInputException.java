package com.shiftrepair.application;

/** Deliberately user-safe validation text, distinct from raw storage/domain diagnostics. */
public final class UserInputException extends IllegalArgumentException {
    public UserInputException(String message) { super(message); }
}
