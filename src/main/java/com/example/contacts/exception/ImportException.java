package com.example.contacts.exception;

/**
 * Thrown by the bulk-import service path for system-level failures that should
 * abort the operation before any contacts are written: file not found, missing
 * or empty header row. Row-level validation failures (bad phone, missing email)
 * are NOT system failures and do not throw this exception — they appear in the
 * ImportReport as skipped rows.
 */
public class ImportException extends RuntimeException {
    public ImportException(String message) { super(message); }
    public ImportException(String message, Throwable cause) { super(message, cause); }
}
