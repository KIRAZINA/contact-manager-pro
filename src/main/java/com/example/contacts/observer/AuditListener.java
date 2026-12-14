package com.example.contacts.observer;

/**
 * Subscriber for audit events. Invoked asynchronously on the audit
 * dispatcher's thread — implementations must be thread-safe and should
 * be fast/non-blocking (e.g. enqueue only). Exceptions thrown here are
 * caught by the dispatcher and never affect command execution.
 */
@FunctionalInterface
public interface AuditListener {
    void onAuditEvent(AuditEvent event);
}
