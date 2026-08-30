package com.example.contacts.observer;

import com.example.contacts.command.Command;
import com.example.contacts.command.CreateContactCommand;
import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.repository.SqliteContactRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for the refactored AuditLogger (JSON Lines format + numbered rotation).
 */
class AuditLoggerTest {

    @TempDir
    Path tempDir;

    private SqliteContactRepository repo;
    private Command createCommand;
    private Path auditFile;

    @BeforeEach
    void setup() {
        Path dbPath = tempDir.resolve("audit-test.db");
        repo = new SqliteContactRepository(dbPath.toString());

        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        createCommand = new CreateContactCommand(repo, c);

        auditFile = tempDir.resolve("audit.log");
    }

    @AfterEach
    void tearDown() {
        if (repo != null) {
            repo.close();
        }
    }

    @Test
    void logShouldWriteJsonLineToFile() throws IOException {
        AuditLogger logger = new AuditLogger(auditFile, false);

        logger.log(createCommand, "EXECUTE");

        String content = Files.readString(auditFile);
        assertTrue(content.contains("\"action\":\"EXECUTE\""), "Entry must contain action field");
        assertTrue(content.contains("\"command\":\"CreateContactCommand\""), "Entry must contain command name");
    }

    @Test
    void logShouldIncludeTimestampInIsoFormat() throws IOException {
        AuditLogger logger = new AuditLogger(auditFile, false);

        logger.log(createCommand, "EXECUTE");

        String content = Files.readString(auditFile);
        java.util.regex.Pattern pattern =
                java.util.regex.Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}");
        assertTrue(pattern.matcher(content).find(),
                "Expected ISO timestamp in output: " + content);
    }

    @Test
    void logShouldIncludeCommandDescription() throws IOException {
        AuditLogger logger = new AuditLogger(auditFile, false);

        logger.log(createCommand, "EXECUTE");

        String content = Files.readString(auditFile);
        assertTrue(content.contains("Ivan Petrenko"), "Entry must contain contact name from description");
    }

    @Test
    void logShouldNotThrowWhenAlsoConsoleIsTrue() {
        AuditLogger logger = new AuditLogger(auditFile, true);
        assertDoesNotThrow(() -> logger.log(createCommand, "EXECUTE"));
    }

    @Test
    void multipleLogCallsShouldProduceOneLineEach() throws IOException {
        AuditLogger logger = new AuditLogger(auditFile, false);

        logger.log(createCommand, "EXECUTE");
        logger.log(createCommand, "UNDO");

        List<String> lines = Files.readAllLines(auditFile);
        long nonBlank = lines.stream().filter(l -> !l.isBlank()).count();
        assertEquals(2, nonBlank, "Expected 2 non-blank JSON lines");
        assertTrue(lines.get(0).contains("EXECUTE"));
        assertTrue(lines.get(1).contains("UNDO"));
    }

    @Test
    void logShouldRotateWhenFileSizeExceedsThreshold() throws IOException {
        AuditLogger logger = new AuditLogger(auditFile, 1L, false);

        logger.log(createCommand, "EXECUTE");
        assertTrue(Files.exists(auditFile));

        logger.log(createCommand, "UNDO");

        Path backup = auditFile.resolveSibling("audit.log.1");
        assertTrue(Files.exists(backup), "Backup file audit.log.1 must exist after rotation");

        String newContent = Files.readString(auditFile);
        assertTrue(newContent.contains("UNDO"), "New log file must contain the post-rotation entry");
    }

    @Test
    void rotationShouldShiftExistingBackupsAndPreserveHistory() throws IOException {
        // Use maxBackups=3 and a 1-byte threshold so every log() call rotates.
        AuditLogger logger = new AuditLogger(auditFile, 1L, 3, false);

        // Round 1: creates audit.log with one entry.
        logger.log(createCommand, "EXECUTE");
        // Round 2: rotates audit.log -> audit.log.1, writes fresh.
        logger.log(createCommand, "EXECUTE");
        // Round 3: rotates audit.log -> audit.log.1, shifts old .1 -> .2, writes fresh.
        logger.log(createCommand, "EXECUTE");

        assertTrue(Files.exists(auditFile.resolveSibling("audit.log.1")));
        assertTrue(Files.exists(auditFile.resolveSibling("audit.log.2")));
        assertFalse(Files.exists(auditFile.resolveSibling("audit.log.3")),
                "After 3 rounds with maxBackups=3, slot .3 should not exist yet");
    }

    @Test
    void rotationShouldDropOldestWhenMaxBackupsExceeded() throws IOException {
        AuditLogger logger = new AuditLogger(auditFile, 1L, 3, false);

        // 4 log calls = 4 rotations: oldest should fall off the back of the 3-slot ring.
        for (int i = 0; i < 4; i++) {
            logger.log(createCommand, "EXECUTE");
        }

        assertTrue(Files.exists(auditFile.resolveSibling("audit.log.1")));
        assertTrue(Files.exists(auditFile.resolveSibling("audit.log.2")));
        assertTrue(Files.exists(auditFile.resolveSibling("audit.log.3")));
        assertFalse(Files.exists(auditFile.resolveSibling("audit.log.4")),
                "Oldest backup must be discarded once maxBackups slots are full");
    }

    @Test
    void constructorShouldRejectMaxBackupsLessThanOne() {
        assertThrows(IllegalArgumentException.class,
                () -> new AuditLogger(auditFile, 1024L, 0, false));
        assertThrows(IllegalArgumentException.class,
                () -> new AuditLogger(auditFile, 1024L, -1, false));
    }
}
