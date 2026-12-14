package com.example.contacts.view;

import com.example.contacts.controller.ContactController;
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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ConsoleView tests with simulated stdin/stdout. Verifies that invalid input
 * is reported gracefully and the menu loop keeps running instead of the JVM
 * terminating (Phase 1 stabilization).
 */
class ConsoleViewTest {

    @TempDir
    Path tempDir;

    private InputStream originalIn;
    private PrintStream originalOut;
    private ByteArrayOutputStream capturedOut;
    private SqliteContactRepository repo;
    private ContactController controller;
    private Path auditLogPath;

    @BeforeEach
    void setup() {
        originalIn = System.in;
        originalOut = System.out;
        capturedOut = new ByteArrayOutputStream();
        System.setOut(new PrintStream(capturedOut, true, StandardCharsets.UTF_8));
        repo = new SqliteContactRepository(tempDir.resolve("view-test.db").toString());
        // Shared controller (hence shared CommandManager) across simulated runs
        // within a test, mirroring Application's single wiring. An AuditLogger
        // is attached (console echo off) so tests can verify audit entries.
        CommandManager commandManager = new CommandManager();
        auditLogPath = tempDir.resolve("audit.log");
        commandManager.setLogger(new AuditLogger(auditLogPath, false));
        controller = new ContactController(new ContactService(repo, commandManager));
    }

    @AfterEach
    void tearDown() {
        System.setIn(originalIn);
        System.setOut(originalOut);
        if (repo != null) {
            repo.close();
        }
    }

    private ConsoleView newViewWithInput(String input) {
        System.setIn(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
        return new ConsoleView(controller);
    }

    private String runWithInput(String input) {
        capturedOut.reset();
        newViewWithInput(input).start();
        return output();
    }

    private Contact seed(String firstName, String lastName, String phone, String email) {
        Contact c = Contact.createNew(firstName, lastName,
                phone == null ? List.of() : List.of(new PhoneNumber(phone)),
                email == null ? List.of() : List.of(new Email(email)), null);
        repo.save(c);
        return c;
    }

    private String output() {
        return capturedOut.toString(StandardCharsets.UTF_8);
    }

    @Test
    void invalidPhoneInAddContactPrintsErrorAndKeepsMenuRunning() {
        // "123" normalizes to 3 digits (< 7) -> ValidationException from PhoneNumber.
        // After the error the loop must re-display the menu and accept "9" to exit.
        String input = String.join("\n",
                "1",        // add contact
                "Ivan",     // first name
                "Petrenko", // last name
                "123",      // invalid phone -> throws during parsing
                "9"         // exit (consumed by next menu iteration)
        ) + "\n";

        assertDoesNotThrow(() -> newViewWithInput(input).start());

        String out = output();
        assertTrue(out.contains("Error:"), "must print a graceful error, got:\n" + out);
        assertTrue(out.contains("phone"), "error should mention the phone problem, got:\n" + out);
        assertTrue(out.contains("Exit..."), "menu loop must survive and exit via '9', got:\n" + out);
        assertEquals(2, out.split("Menu:", -1).length - 1,
                "menu must be displayed before the command and again after the error");
        assertTrue(repo.findAll().isEmpty(), "no partially-created contact may be persisted");
    }

    @Test
    void validContactCanBeAddedAndListed() {
        String input = String.join("\n",
                "1", "Ivan", "Petrenko", "0671234567", "ivan@test.com", "",
                "2",        // list
                "9"         // exit
        ) + "\n";

        assertDoesNotThrow(() -> newViewWithInput(input).start());

        String out = output();
        assertTrue(out.contains("Contact created:"), "got:\n" + out);
        assertTrue(out.contains("Ivan Petrenko"), "list must show the contact, got:\n" + out);
        assertEquals(1, repo.findAll().size());
    }

    @Test
    void updatingExistingContactPersistsChangeAndUndoRestores() {
        Contact c = seed("Ivan", "Petrenko", "0671234567", "ivan@test.com");

        // Edit: keep first name + phones + emails + address (blank), change last name.
        String out = runWithInput(String.join("\n",
                "u", c.getId().toString(), "", "Kovalenko", "", "", "", "9") + "\n");
        assertTrue(out.contains("Contact updated:"), "got:\n" + out);
        assertEquals("Kovalenko", repo.findById(c.getId()).orElseThrow().getLastName());
        assertEquals("Ivan", repo.findById(c.getId()).orElseThrow().getFirstName());

        // Undo via menu "7" (same CommandManager/controller) must restore prior state.
        String undoOut = runWithInput("7\n9\n");
        assertTrue(undoOut.contains("Undo completed"), "got:\n" + undoOut);
        assertEquals("Petrenko", repo.findById(c.getId()).orElseThrow().getLastName());
    }

    @Test
    void editingArchivedContactIsRejectedGracefully() {
        Contact c = seed("Ivan", "Petrenko", "0671234567", "ivan@test.com");
        c.archive();
        repo.save(c);

        String out = runWithInput("u\n" + c.getId() + "\n9\n");

        assertTrue(out.contains("archived") && out.contains("cannot be edited"), "got:\n" + out);
        Contact stored = repo.findById(c.getId()).orElseThrow();
        assertEquals("Petrenko", stored.getLastName());
        assertEquals(com.example.contacts.domain.enum_.ContactStatus.ARCHIVED, stored.getStatus());
    }

    @Test
    void filteringByStatusShowsOnlyMatchingContacts() {
        seed("ActiveUser", "Stay", "0671111111", null);
        Contact archived = seed("ArchUser", "Gone", "0672222222", null);
        archived.archive();
        repo.save(archived);

        String out = runWithInput("f\n1\nARCHIVED\n9\n");

        assertTrue(out.contains("ArchUser Gone"), "got:\n" + out);
        assertFalse(out.contains("ActiveUser"), "active contact must be filtered out, got:\n" + out);
    }

    @Test
    void filteringByCreatedDateRangeShowsMatchingContacts() {
        seed("TodayOne", "Alpha", "0671111111", null);
        seed("TodayTwo", "Beta", "0672222222", null);
        String today = LocalDate.now().toString();

        String out = runWithInput("f\n2\n" + today + "\n" + today + "\n9\n");

        assertTrue(out.contains("TodayOne Alpha"), "got:\n" + out);
        assertTrue(out.contains("TodayTwo Beta"), "got:\n" + out);
    }

    @Test
    void filteringWithInvalidDatePrintsErrorAndKeepsRunning() {
        seed("Ivan", "Petrenko", "0671234567", null);

        String out = runWithInput("f\n2\nnot-a-date\n2026-01-01\n9\n");

        assertTrue(out.contains("Error:"), "invalid date must print Error, got:\n" + out);
        assertTrue(out.contains("Exit..."), "menu loop must survive invalid date, got:\n" + out);
        assertEquals(1, repo.findAll().size());
    }

    @Test
    void sortingByLastNameOrdersContacts() {
        seed("Aaron", "Zulu", "0671111111", null);
        seed("Zoe", "Alpha", "0672222222", null);

        String out = runWithInput("s\n1\n9\n");

        int alphaIdx = out.indexOf("Zoe Alpha");
        int zuluIdx = out.indexOf("Aaron Zulu");
        assertTrue(alphaIdx >= 0 && zuluIdx >= 0 && alphaIdx < zuluIdx,
                "Alpha must be listed before Zulu, got:\n" + out);
    }

    @Test
    void batchDeleteRemovesMultipleContacts() {
        Contact c1 = seed("One", "First", "0671111111", null);
        Contact c2 = seed("Two", "Second", "0672222222", null);
        Contact c3 = seed("Three", "Third", "0673333333", null);

        String out = runWithInput("b\n" + c1.getId() + ", " + c2.getId() + "\n9\n");

        assertTrue(out.contains("Deleted 2 contact(s)."), "got:\n" + out);
        assertEquals(1, repo.findAll().size());
        assertEquals(c3.getId(), repo.findAll().get(0).getId());
    }

    @Test
    void batchDeleteIsAuditedAndUndoableAndRedoable() throws Exception {
        Contact c1 = seed("One", "First", "0671111111", null);
        Contact c2 = seed("Two", "Second", "0672222222", null);
        Contact c3 = seed("Three", "Third", "0673333333", null);

        String out = runWithInput("b\n" + c1.getId() + ", " + c2.getId() + "\n9\n");
        assertTrue(out.contains("Deleted 2 contact(s)."), "got:\n" + out);
        assertEquals(1, repo.findAll().size());

        // Batch delete runs through CommandManager: exactly one EXECUTE audit entry.
        String audit = Files.readString(auditLogPath);
        assertTrue(audit.contains("\"action\":\"EXECUTE\""), audit);
        assertTrue(audit.contains("\"command\":\"BulkDeleteContactsCommand\""), audit);
        assertTrue(audit.contains("Bulk-deleting 2 contact(s)"), audit);

        // Undo via "7" restores both contacts (single undo step for the batch).
        runWithInput("7\n9\n");
        assertEquals(3, repo.findAll().size());

        // Redo via "8" deletes them again.
        runWithInput("8\n9\n");
        assertEquals(1, repo.findAll().size());
        assertEquals(c3.getId(), repo.findAll().get(0).getId());

        String finalAudit = Files.readString(auditLogPath);
        assertTrue(finalAudit.contains("\"action\":\"UNDO\""), finalAudit);
        assertTrue(finalAudit.contains("\"action\":\"REDO\""), finalAudit);
    }

    @Test
    void eofMidPromptExitsGracefullyWithoutStackTrace() {
        // EOF while addContact waits for the last-name line.
        String input = "1\nIvan\n";

        assertDoesNotThrow(() -> newViewWithInput(input).start());

        String out = output();
        assertTrue(out.contains("Exit..."), "EOF mid-prompt must exit gracefully, got:\n" + out);
        assertTrue(repo.findAll().isEmpty());
    }
}
