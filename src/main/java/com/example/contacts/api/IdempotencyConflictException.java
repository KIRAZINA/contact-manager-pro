package com.example.contacts.api;

/**
 * Thrown when an {@code Idempotency-Key} is reused with a different request
 * payload hash than the originally stored one (HTTP 409).
 */
public class IdempotencyConflictException extends RuntimeException {

    public IdempotencyConflictException(String message) {
        super(message);
    }
}
