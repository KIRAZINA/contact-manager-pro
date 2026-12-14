package com.example.contacts.repository;

import java.util.Optional;

/**
 * Persistence port for HTTP Idempotency-Key records (SQLite-backed).
 * Allows safe replay of POST responses: the same key with the same request
 * hash replays the stored status/body; the same key with a different hash
 * is a conflict.
 */
public interface IdempotencyRepository {

    /** One stored idempotency record. */
    record IdempotencyRecord(String key,
                             String requestHash,
                             int statusCode,
                             String responseBody,
                             String createdAt) { }

    Optional<IdempotencyRecord> findIdempotencyRecord(String key);

    void saveIdempotencyRecord(IdempotencyRecord record);
}
