package com.ordermanagement.common.exception;

/**
 * Thrown when an account is temporarily locked due to repeated failed login attempts.
 * Maps to HTTP 423 (Locked).
 */
public class AccountLockedException extends RuntimeException {
    public AccountLockedException(long minutesRemaining) {
        super("Account temporarily locked due to repeated failed login attempts. Try again in "
                + Math.max(1L, minutesRemaining) + " minute(s).");
    }
}
