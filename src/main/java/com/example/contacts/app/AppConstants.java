package com.example.contacts.app;

/**
 * Centralised project-level constants. Single source of truth for filenames,
 * intervals, and rotation thresholds that would otherwise be scattered across
 * the application entry point. Intentionally not driven by env vars or config
 * files: this is a single-user console tool.
 */
public final class AppConstants {

    private AppConstants() { }

    public static final String DB_FILE  = "contacts.db";
    public static final String CSV_FILE = "contacts.csv";
    public static final String CSV_BAK  = "contacts.csv.bak";
    public static final String AUDIT_LOG_FILE = "audit.log";

    /** Periodic background flush interval (crash-safe shutdown safety net). */
    public static final int FLUSH_INTERVAL_SECONDS = 60;
}
