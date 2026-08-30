package com.example.contacts.command;

import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.repository.SqliteContactRepository;
import com.example.contacts.service.CommandManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BulkImportContactsCommandTest {

    @TempDir
    Path tempDir;

    private SqliteContactRepository repo;
    private CommandManager manager;

    @BeforeEach
    void setup() {
        repo = new SqliteContactRepository(tempDir.resolve("bulk-cmd-test.db").toString());
        manager = new CommandManager();
    }

    @AfterEach
    void tearDown() {
        if (repo != null) repo.close();
    }

    private Contact contact(String first, String last, String phone, String email) {
        return Contact.createNew(first, last,
                List.of(new PhoneNumber(phone)),
                List.of(new Email(email)),
                null);
    }

    @Test
    void executeShouldPersistEntireBatchAtomically() {
        List<Contact> batch = List.of(
                contact("Ivan", "Petrenko", "+380671234567", "ivan@test.com"),
                contact("Petro", "Ivanenko", "+380509876543", "petro@test.com")
        );
        ImportReport report = new ImportReport(batch, List.of(), List.of(), List.of());
        BulkImportContactsCommand cmd = new BulkImportContactsCommand(repo, batch, report);

        manager.executeCommand(cmd);

        assertEquals(2, repo.findAll().size());
        assertTrue(repo.findById(batch.get(0).getId()).isPresent());
        assertTrue(repo.findById(batch.get(1).getId()).isPresent());
    }

    @Test
    void undoShouldRemoveEntireBatchAndRedoShouldRestore() {
        List<Contact> batch = List.of(
                contact("Anna", "Koval", "+380931112233", "anna@test.com")
        );
        ImportReport report = new ImportReport(batch, List.of(), List.of(), List.of());
        BulkImportContactsCommand cmd = new BulkImportContactsCommand(repo, batch, report);

        manager.executeCommand(cmd);
        assertEquals(1, repo.findAll().size());

        manager.undo();
        assertEquals(0, repo.findAll().size());

        manager.redo();
        assertEquals(1, repo.findAll().size());
    }

    @Test
    void emptyBatchShouldBeANoOp() {
        List<Contact> batch = List.of();
        ImportReport report = new ImportReport(batch,
                List.of(new ImportReport.RowSkip(2, "bad email")),
                List.of(), List.of());
        BulkImportContactsCommand cmd = new BulkImportContactsCommand(repo, batch, report);

        assertDoesNotThrow(() -> manager.executeCommand(cmd));
        assertEquals(0, repo.findAll().size());
    }

    @Test
    void descriptionShouldIncludeSummary() {
        Contact c = contact("Ivan", "Petrenko", "+380671234567", "ivan@test.com");
        ImportReport report = new ImportReport(
                List.of(c), List.of(),
                List.of(new ImportReport.Duplicate("email:ivan@test.com", "(earlier row)")),
                List.of());
        BulkImportContactsCommand cmd = new BulkImportContactsCommand(repo, List.of(c), report);

        String desc = cmd.description();
        assertTrue(desc.contains("Bulk-importing"));
        assertTrue(desc.contains("accepted=1"));
        assertTrue(desc.contains("within-file=1"));
    }
}
