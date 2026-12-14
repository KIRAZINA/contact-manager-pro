package com.example.contacts.observer;

/**
 * One structured audit event, mirroring a single JSON-Lines entry in
 * {@code audit.log} and delivered to registered {@link AuditListener}s
 * (e.g. the SSE audit stream).
 *
 * @param timestamp ISO local date-time of the event
 * @param action    EXECUTE, UNDO, or REDO
 * @param command   simple class name of the command that ran
 * @param detail    command description text
 */
public record AuditEvent(String timestamp, String action, String command, String detail) { }
