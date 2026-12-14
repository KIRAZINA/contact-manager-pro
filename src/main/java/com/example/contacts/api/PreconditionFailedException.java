package com.example.contacts.api;

/** Thrown when an {@code If-Match} ETag does not match the current contact ETag (HTTP 412). */
public class PreconditionFailedException extends RuntimeException {

    private final String currentEtag;

    public PreconditionFailedException(String message, String currentEtag) {
        super(message);
        this.currentEtag = currentEtag;
    }

    /** Current (quoted) ETag header value, may be null. */
    public String currentEtag() {
        return currentEtag;
    }
}
