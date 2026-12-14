package com.example.contacts.observer;

import com.example.contacts.command.Command;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Audit logger: records all executed commands in JSON Lines format.
 *
 * Improvements (see Architectural Review):
 *  - Issue 8.3: Plain-text format replaced with JSON Lines (one JSON object per line).
 *               This makes log entries machine-parseable without an external library.
 *  - Issue 8.2: Size-based log rotation — when the log file exceeds {@code maxLogBytes}
 *               the current file is renamed to {@code audit.log.1} and a fresh file is
 *               started. Numbered rotation keeps up to {@code maxBackups} generations.
 *  - Issue 8.1: In the SQLite design, audit is called after {@code repo.save()} returns,
 *               so the log never records an operation that failed to persist.
 *
 * Example entry:
 * <pre>
 * {"timestamp":"2026-05-25T18:00:00","action":"EXECUTE","command":"CreateContactCommand","detail":"Creating a contact John Doe"}
 * </pre>
 */
public final class AuditLogger {

    /** Default rotation threshold: 10 MB */
    public static final long DEFAULT_MAX_LOG_BYTES = 10L * 1024 * 1024;

    /** Default number of rotated backups retained (audit.log.1 ... audit.log.N). */
    public static final int DEFAULT_MAX_BACKUPS = 3;

    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final Path logPath;
    private final long maxLogBytes;
    private final int maxBackups;
    private final boolean alsoConsole;

    /** Registered audit listeners (e.g. SSE clients); thread-safe snapshot iteration. */
    private final CopyOnWriteArrayList<AuditListener> listeners = new CopyOnWriteArrayList<>();

    /**
     * Single-thread daemon dispatcher: listeners are invoked off the caller's
     * thread so slow/broken subscribers never block command execution or the
     * synchronized file write in {@link #log(Command, String)}.
     */
    private final ExecutorService dispatcher = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "audit-dispatcher");
        t.setDaemon(true);
        return t;
    });

    /**
     * @param logPath      path to {@code audit.log}
     * @param maxLogBytes  rotate when file exceeds this size in bytes
     * @param maxBackups   number of rotated backups to keep ({@code audit.log.1} ...
     *                     {@code audit.log.N}); oldest is discarded on overflow.
     * @param alsoConsole  mirror each entry to stdout
     */
    public AuditLogger(Path logPath, long maxLogBytes, int maxBackups, boolean alsoConsole) {
        if (maxBackups < 1) {
            throw new IllegalArgumentException("maxBackups must be >= 1, got " + maxBackups);
        }
        this.logPath      = logPath;
        this.maxLogBytes  = maxLogBytes;
        this.maxBackups   = maxBackups;
        this.alsoConsole  = alsoConsole;
    }

    /** Convenience constructor that uses the default 10 MB rotation threshold and 3 backups. */
    public AuditLogger(Path logPath, long maxLogBytes, boolean alsoConsole) {
        this(logPath, maxLogBytes, DEFAULT_MAX_BACKUPS, alsoConsole);
    }

    /** Convenience constructor that uses the default 10 MB rotation threshold and 3 backups. */
    public AuditLogger(Path logPath, boolean alsoConsole) {
        this(logPath, DEFAULT_MAX_LOG_BYTES, DEFAULT_MAX_BACKUPS, alsoConsole);
    }

    /**
     * Appends a JSON Lines entry for the given command action.
     * Rotates the log file first if it has grown beyond {@code maxLogBytes}.
     * Registered listeners are notified asynchronously (see {@link #dispatch}).
     */
    public synchronized void log(Command cmd, String action) {
        rotateIfNeeded();
        String timestamp = LocalDateTime.now().format(ISO);
        String entry = buildJsonEntry(cmd, action, timestamp);
        try {
            Files.writeString(
                    logPath,
                    entry + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
            );
        } catch (IOException e) {
            System.err.println("Audit log write error: " + e.getMessage());
        }
        if (alsoConsole) {
            System.out.println("[AUDIT] " + entry);
        }
        dispatch(new AuditEvent(timestamp, action,
                cmd.getClass().getSimpleName(), cmd.description()));
    }

    /** Registers a listener for future audit events (idempotent per instance). */
    public void addListener(AuditListener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    /** Unregisters a previously added listener; unknown listeners are ignored. */
    public void removeListener(AuditListener listener) {
        listeners.remove(listener);
    }

    /**
     * Enqueues an event for asynchronous delivery. Only the enqueue happens
     * on the caller thread (inside the synchronized {@link #log} monitor);
     * listener invocation runs on the single daemon dispatcher thread and
     * per-listener failures are caught so they can never affect execution.
     */
    private void dispatch(AuditEvent event) {
        if (listeners.isEmpty()) return;
        List<AuditListener> snapshot = new ArrayList<>(listeners);
        try {
            dispatcher.execute(() -> {
                for (AuditListener listener : snapshot) {
                    try {
                        listener.onAuditEvent(event);
                    } catch (Exception e) {
                        System.err.println("Audit listener error: " + e.getMessage());
                    }
                }
            });
        } catch (RuntimeException rejected) {
            System.err.println("Audit dispatch rejected: " + rejected.getMessage());
        }
    }

    // ---------- private helpers ----------

    /**
     * Builds a single-line JSON object without an external JSON library.
     * Field ordering: timestamp → action → command → detail.
     */
    private String buildJsonEntry(Command cmd, String action, String timestamp) {
        String cmdName   = cmd.getClass().getSimpleName();
        String detail    = escapeJson(cmd.description());
        return "{"
                + "\"timestamp\":\"" + timestamp    + "\","
                + "\"action\":\""    + action        + "\","
                + "\"command\":\""   + cmdName       + "\","
                + "\"detail\":\""    + detail        + "\""
                + "}";
    }

    /**
     * Minimal JSON string escaping: backslash, double-quote, and common control chars.
     */
    private String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    /**
     * Numbered rotation: when {@code audit.log} exceeds {@code maxLogBytes}, shift
     * {@code audit.log.N-1} → {@code audit.log.N} (discarding the oldest if {@code N
     * == maxBackups}), then {@code audit.log} → {@code audit.log.1}, and start fresh.
     * A {@code maxBackups} of 3 keeps {@code audit.log.1}, {@code audit.log.2},
     * {@code audit.log.3}; older generations are dropped on the next rotation.
     */
    private void rotateIfNeeded() {
        try {
            if (!Files.exists(logPath) || Files.size(logPath) < maxLogBytes) {
                return;
            }
            String name = logPath.getFileName().toString();
            Path parent = logPath.getParent();

            // Drop the oldest if it already exists at the max-backup slot.
            Path oldest = parent == null
                    ? Path.of(name + "." + maxBackups)
                    : parent.resolve(name + "." + maxBackups);
            Files.deleteIfExists(oldest);

            // Shift audit.log.(N-1) → audit.log.N, working from highest to lowest
            // so we never overwrite a slot we still need to read from.
            for (int i = maxBackups - 1; i >= 1; i--) {
                Path src = parent == null
                        ? Path.of(name + "." + i)
                        : parent.resolve(name + "." + i);
                if (!Files.exists(src)) continue;
                Path dst = parent == null
                        ? Path.of(name + "." + (i + 1))
                        : parent.resolve(name + "." + (i + 1));
                Files.move(src, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }

            // Move the active log to slot .1.
            Path first = parent == null
                    ? Path.of(name + ".1")
                    : parent.resolve(name + ".1");
            Files.move(logPath, first, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            System.err.println("Audit log rotation error: " + e.getMessage());
        }
    }
}
