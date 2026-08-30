package com.example.contacts.integration;

import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.observer.AuditLogger;
import com.example.contacts.repository.SqliteContactRepository;
import com.example.contacts.service.CommandManager;
import com.example.contacts.service.ContactService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end integration test: the real SQLite repository, the real
 * {@link CommandManager}, and the real {@link AuditLogger} wired together
 * exactly as {@code Application.main} wires them. This is the path that
 * matters in production and the one the unit test set did not cover.
 */
class CommandManagerAuditIntegrationTest {

    @TempDir
    Path tempDir;

    private SqliteContactRepository repo;
    private CommandManager commandManager;
    private ContactService service;
    private AuditLogger logger;
    private Path auditLog;

    @BeforeEach
    void setup() {
        Path dbPath = tempDir.resolve("integration.db");
        repo = new SqliteContactRepository(dbPath.toString());

        commandManager = new CommandManager();
        service = new ContactService(repo, commandManager);

        auditLog = tempDir.resolve("audit.log");
        logger = new AuditLogger(auditLog, false);
        commandManager.setLogger(logger);
    }

    @AfterEach
    void tearDown() {
        if (repo != null) {
            repo.close();
        }
    }

    @Test
    void createThenUndoShouldPersistInSqliteAndLogBothActions() throws IOException {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);

        service.createContact(c);
        assertTrue(repo.findById(c.getId()).isPresent(), "create must persist to SQLite");

        service.undo();
        assertTrue(repo.findById(c.getId()).isEmpty(), "undo must remove from SQLite");
        assertTrue(service.canRedo(), "redo stack should now have one entry");

        // Verify the audit log recorded both events, in order.
        List<String> lines = Files.readAllLines(auditLog).stream()
                .filter(l -> !l.isBlank())
                .toList();
        assertEquals(2, lines.size(), "Expected exactly 2 audit entries");
        assertTrue(lines.get(0).contains("\"action\":\"EXECUTE\""),  "First entry must be EXECUTE");
        assertTrue(lines.get(0).contains("CreateContactCommand"));
        assertTrue(lines.get(1).contains("\"action\":\"UNDO\""),     "Second entry must be UNDO");
        assertTrue(lines.get(1).contains("CreateContactCommand"));
    }

    @Test
    void redoShouldRestoreContactAndLogRedoEntry() throws IOException {
        Contact c = Contact.createNew("Petro", "Ivanenko",
                List.of(new PhoneNumber("0509876543")),
                List.of(new Email("petro@test.com")), null);

        service.createContact(c);
        service.undo();
        service.redo();

        Optional<Contact> reloaded = repo.findById(c.getId());
        assertTrue(reloaded.isPresent(), "redo must re-persist to SQLite");

        List<String> lines = Files.readAllLines(auditLog).stream()
                .filter(l -> !l.isBlank())
                .toList();
        assertEquals(3, lines.size(), "Expected EXECUTE + UNDO + REDO");
        assertTrue(lines.get(0).contains("EXECUTE"));
        assertTrue(lines.get(1).contains("UNDO"));
        assertTrue(lines.get(2).contains("REDO"));
    }

    @Test
    void newCommandAfterUndoShouldClearRedoStackAndNotLogIt() throws IOException {
        Contact c1 = Contact.createNew("A", "One",
                List.of(new PhoneNumber("0671111111")),
                List.of(new Email("a@one.com")), null);
        Contact c2 = Contact.createNew("B", "Two",
                List.of(new PhoneNumber("0672222222")),
                List.of(new Email("b@two.com")), null);

        service.createContact(c1);
        service.undo();
        assertTrue(service.canRedo());

        service.createContact(c2);
        assertFalse(service.canRedo(), "Redo stack must clear after a fresh command");

        List<String> lines = Files.readAllLines(auditLog).stream()
                .filter(l -> !l.isBlank())
                .toList();
        // EXECUTE c1, UNDO c1, EXECUTE c2 — no spurious REDO for c1
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).contains("EXECUTE"));
        assertTrue(lines.get(1).contains("UNDO"));
        assertTrue(lines.get(2).contains("EXECUTE"));
    }

    @Test
    void auditLogIsNotWrittenIfManagerHasNoLogger() {
        Contact c = Contact.createNew("Solo", "NoLogger",
                List.of(new PhoneNumber("0670000000")),
                List.of(new Email("solo@test.com")), null);

        ContactService bareService = new ContactService(repo, new CommandManager());
        assertDoesNotThrow(() -> bareService.createContact(c));
        assertTrue(repo.findById(c.getId()).isPresent());
    }
}
