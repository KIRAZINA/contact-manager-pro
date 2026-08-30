package com.example.contacts.exception;

/**
 * Thrown by the export service path when the destination file already exists.
 * This is the same class of guard as the audit log rotation policy: refuse a
 * write that would silently destroy prior data, rather than overwriting.
 */
public class ExportException extends RuntimeException {
    public ExportException(String message) { super(message); }
}
