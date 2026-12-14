package com.example.contacts.app;

import com.example.contacts.api.ContactApiServer;
import com.example.contacts.controller.ContactController;
import com.example.contacts.domain.entity.Contact;
import com.example.contacts.observer.AuditLogger;
import com.example.contacts.repository.SqliteContactRepository;
import com.example.contacts.service.CommandManager;
import com.example.contacts.service.ContactService;
import com.example.contacts.util.CsvImporter;
import com.example.contacts.view.ConsoleView;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Application entry point.
 *
 * Improvements (see Architectural Review):
 *  - Issue 4.x:  Uses SqliteContactRepository
 *  - Issue 9.2:  JVM shutdown hook calls service.flush() on SIGTERM / normal exit
 *  - Issue 9.2:  Periodic background flush every 60 s (extra safety net)
 *  - Issue 8.1:  AuditLogger now receives a Path and writes only after successful
 *                persistence (audit is called post-save inside CommandManager)
 *  - Migration:  Detects existing contacts.csv and imports its data into SQLite
 */
public final class Application {

    public static void main(String[] args) {
        // -------------------------------------------------------
        // 0. Startup mode: CLI (default), --server (HTTP only),
        //    or --hybrid (HTTP background + CLI foreground).
        //    Port: --port=N, else $PORT, else 8080.
        // -------------------------------------------------------
        boolean serverMode = false;
        boolean hybridMode = false;
        int port = defaultPort();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--server")) {
                serverMode = true;
            } else if (arg.equals("--hybrid")) {
                hybridMode = true;
            } else if (arg.startsWith("--port=")) {
                port = parsePort(arg.substring("--port=".length()), port);
            } else if (arg.equals("--port") && i + 1 < args.length) {
                port = parsePort(args[++i], port);
            }
        }

        // -------------------------------------------------------
        // 1. Initialize SQLite repository (Issue 4.x)
        // -------------------------------------------------------
        SqliteContactRepository repository = new SqliteContactRepository(AppConstants.DB_FILE);

        // -------------------------------------------------------
        // 2. Migrate existing contacts.csv → SQLite (if present)
        // -------------------------------------------------------
        migrateCsvIfPresent(repository);

        // -------------------------------------------------------
        // 3. Initialize CommandManager + JSON audit logger (Issue 8.3)
        // -------------------------------------------------------
        CommandManager commandManager = new CommandManager();
        Path auditPath = Path.of(AppConstants.AUDIT_LOG_FILE);
        AuditLogger logger = new AuditLogger(auditPath, true);
        commandManager.setLogger(logger);
        System.out.println("Audit logger initialised: " + auditPath.toAbsolutePath());

        // -------------------------------------------------------
        // 4. Initialize service and controller
        // -------------------------------------------------------
        ContactService service    = new ContactService(repository, commandManager);
        ContactController controller = new ContactController(service);

        // -------------------------------------------------------
        // 5. Crash-safe shutdown hook — stop HTTP server (if any),
        //    then flush on SIGTERM (Issue 9.2)
        // -------------------------------------------------------
        AtomicReference<ContactApiServer> apiServerRef = new AtomicReference<>();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("[Shutdown] Flushing data...");
            ContactApiServer api = apiServerRef.get();
            if (api != null) {
                try { api.stop(); } catch (Exception e) {
                    System.err.println("[Shutdown] HTTP server stop error: " + e.getMessage());
                }
            }
            service.flush(); // WAL checkpoint
            repository.close();
            System.out.println("[Shutdown] Flush complete.");
        }, "shutdown-flush"));

        // -------------------------------------------------------
        // 6. Periodic background flush every 60 s (Issue 9.2)
        //    Uses a daemon thread so it never prevents JVM exit.
        // -------------------------------------------------------
        ScheduledExecutorService scheduler =
                Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "periodic-flush");
                    t.setDaemon(true);
                    return t;
                });
        scheduler.scheduleAtFixedRate(
                () -> {
                    try { service.flush(); }
                    catch (Exception e) {
                        System.err.println("[Periodic flush] Error: " + e.getMessage());
                    }
                },
                AppConstants.FLUSH_INTERVAL_SECONDS,
                AppConstants.FLUSH_INTERVAL_SECONDS,
                TimeUnit.SECONDS
        );

        // -------------------------------------------------------
        // 6.5. HTTP API server (--server / --hybrid modes)
        // -------------------------------------------------------
        if (serverMode || hybridMode) {
            ContactApiServer apiServer = new ContactApiServer(controller, repository, logger, port);
            apiServerRef.set(apiServer);
            apiServer.start();
            System.out.println("HTTP API listening on port " + apiServer.port()
                    + (hybridMode ? " (hybrid mode)" : " (server mode)"));
        }

        // -------------------------------------------------------
        // 7. Launch the console interface (default + hybrid), or
        //    block the main thread in pure server mode until the
        //    shutdown hook runs (SIGTERM / normal JVM exit).
        // -------------------------------------------------------
        if (serverMode && !hybridMode) {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } else {
            ConsoleView view = new ConsoleView(controller);
            view.start();
        }

        // -------------------------------------------------------
        // 8. Normal-exit flush (shutdown hook also fires, but explicit is cleaner)
        // -------------------------------------------------------
        scheduler.shutdown();
        ContactApiServer apiOnExit = apiServerRef.get();
        if (apiOnExit != null) {
            try { apiOnExit.stop(); } catch (Exception e) {
                System.err.println("[Shutdown] HTTP server stop error: " + e.getMessage());
            }
        }
        service.flush();
        repository.close();
        System.out.println("Data saved. Goodbye.");
    }

    private static int defaultPort() {
        String env = System.getenv("PORT");
        if (env != null && !env.isBlank()) {
            return parsePort(env.trim(), 8080);
        }
        return 8080;
    }

    private static int parsePort(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            System.err.println("Warning: invalid port '" + raw + "' — using " + fallback);
            return fallback;
        }
    }

    /**
     * One-time migration: reads {@code contacts.csv} (if it exists and has content)
     * via the one-shot {@link CsvImporter} and writes each contact into SQLite.
     * On success, the CSV is renamed to {@code .bak} so the migration never repeats.
     */
    private static void migrateCsvIfPresent(SqliteContactRepository repository) {
        Path csvPath = Path.of(AppConstants.CSV_FILE);
        if (!Files.exists(csvPath)) return;

        try {
            if (Files.size(csvPath) == 0) return;
        } catch (IOException e) {
            return; // can't read size — skip migration
        }

        System.out.println("Detected existing contacts.csv — migrating to SQLite...");
        try {
            List<Contact> contacts = CsvImporter.readAll(csvPath);
            int count = 0;
            for (Contact c : contacts) {
                repository.save(c);
                count++;
            }
            Files.move(csvPath, Path.of(AppConstants.CSV_BAK), StandardCopyOption.REPLACE_EXISTING);
            System.out.printf("Migration complete: %d contact(s) imported. " +
                              "Original saved as %s%n", count, AppConstants.CSV_BAK);
        } catch (Exception e) {
            System.err.println("Warning: CSV migration failed — " + e.getMessage() +
                               ". Continuing with empty SQLite database.");
        }
    }
}
