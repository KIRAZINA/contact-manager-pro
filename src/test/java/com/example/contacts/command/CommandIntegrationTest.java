package com.example.contacts.command;

import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.enum_.ContactStatus;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.repository.SqliteContactRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for Command implementations.
 */
class CommandIntegrationTest {

    @TempDir
    Path tempDir;

    private SqliteContactRepository repo;

    @BeforeEach
    void setup() {
        Path dbPath = tempDir.resolve("commands-test.db");
        repo = new SqliteContactRepository(dbPath.toString());
    }

    @AfterEach
    void tearDown() {
        if (repo != null) {
            repo.close();
        }
    }

    // ========== UpdateContactCommand ==========

    @Test
    void updateCommandShouldSaveOldStateForUndo() {
        Contact original = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        repo.save(original);

        Contact updated = new Contact(original.getId(), "Ivan", "Petrenko-Updated",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null,
                original.getCreatedAt(), java.time.LocalDateTime.now(), ContactStatus.ACTIVE);

        UpdateContactCommand cmd = new UpdateContactCommand(repo, updated);
        cmd.execute();

        Contact fromRepo = repo.findById(original.getId()).orElseThrow();
        assertEquals("Petrenko-Updated", fromRepo.getLastName());
    }

    @Test
    void updateCommandUndoShouldRestoreOldState() {
        Contact original = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        repo.save(original);

        Contact updated = new Contact(original.getId(), "Ivan", "Petrenko-Updated",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null,
                original.getCreatedAt(), java.time.LocalDateTime.now(), ContactStatus.ACTIVE);

        UpdateContactCommand cmd = new UpdateContactCommand(repo, updated);
        cmd.execute();
        cmd.undo();

        Contact fromRepo = repo.findById(original.getId()).orElseThrow();
        assertEquals("Petrenko", fromRepo.getLastName());
    }

    // ========== DeleteContactCommand ==========

    @Test
    void deleteCommandShouldRemoveContact() {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        repo.save(c);

        DeleteContactCommand cmd = new DeleteContactCommand(repo, c);
        cmd.execute();

        assertFalse(repo.findById(c.getId()).isPresent());
    }

    @Test
    void deleteCommandUndoShouldRestoreContact() {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        repo.save(c);

        DeleteContactCommand cmd = new DeleteContactCommand(repo, c);
        cmd.execute();
        cmd.undo();

        Contact restored = repo.findById(c.getId()).orElseThrow();
        assertEquals("Ivan", restored.getFirstName());
    }

    // ========== ArchiveContactCommand ==========

    @Test
    void archiveCommandShouldChangeStatusToArchived() {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        repo.save(c);

        ArchiveContactCommand cmd = new ArchiveContactCommand(repo, c);
        cmd.execute();

        Contact archived = repo.findById(c.getId()).orElseThrow();
        assertEquals(ContactStatus.ARCHIVED, archived.getStatus());
    }

    @Test
    void archiveCommandUndoShouldRestoreToActive() {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        repo.save(c);

        ArchiveContactCommand cmd = new ArchiveContactCommand(repo, c);
        cmd.execute();
        cmd.undo();

        Contact restored = repo.findById(c.getId()).orElseThrow();
        assertEquals(ContactStatus.ACTIVE, restored.getStatus());
    }

    @Test
    void archiveCommandShouldBeIdempotent() {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        repo.save(c);

        ArchiveContactCommand cmd = new ArchiveContactCommand(repo, c);
        cmd.execute();
        cmd.execute(); // Second call should not fail

        Contact archived = repo.findById(c.getId()).orElseThrow();
        assertEquals(ContactStatus.ARCHIVED, archived.getStatus());
    }

    // ========== RestoreContactCommand ==========

    @Test
    void restoreCommandShouldChangeStatusToActive() {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        c.archive();
        repo.save(c);

        RestoreContactCommand cmd = new RestoreContactCommand(repo, c);
        cmd.execute();

        Contact restored = repo.findById(c.getId()).orElseThrow();
        assertEquals(ContactStatus.ACTIVE, restored.getStatus());
    }

    @Test
    void restoreCommandUndoShouldArchiveAgain() {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        c.archive();
        repo.save(c);

        RestoreContactCommand cmd = new RestoreContactCommand(repo, c);
        cmd.execute();
        cmd.undo();

        Contact archived = repo.findById(c.getId()).orElseThrow();
        assertEquals(ContactStatus.ARCHIVED, archived.getStatus());
    }

    // ========== BulkDeleteContactsCommand ==========

    @Test
    void bulkDeleteCommandShouldSnapshotOnlyExistingContacts() {
        Contact c1 = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")), List.of(), null);
        Contact c2 = Contact.createNew("Petro", "Ivanenko",
                List.of(new PhoneNumber("0509876543")), List.of(), null);
        Contact c3 = Contact.createNew("Anna", "Koval",
                List.of(new PhoneNumber("0931112233")), List.of(), null);
        repo.save(c1);
        repo.save(c2);
        repo.save(c3);

        // Unknown and null ids (and duplicates) must be ignored by the snapshot.
        BulkDeleteContactsCommand cmd = new BulkDeleteContactsCommand(repo,
                Arrays.asList(c1.getId(), c2.getId(), c1.getId(), UUID.randomUUID(), null));
        cmd.execute();

        assertEquals(2, cmd.deletedCount());
        assertEquals(List.of(c1.getId(), c2.getId()), cmd.deletedIds());
        assertEquals(1, repo.findAll().size());
        assertEquals(c3.getId(), repo.findAll().get(0).getId());
        assertTrue(cmd.description().contains("2"), cmd.description());
    }

    @Test
    void bulkDeleteCommandUndoShouldRestoreAndRedoShouldDeleteAgain() {
        Contact c1 = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")), List.of(), null);
        Contact c2 = Contact.createNew("Petro", "Ivanenko",
                List.of(new PhoneNumber("0509876543")), List.of(), null);
        repo.save(c1);
        repo.save(c2);

        BulkDeleteContactsCommand cmd = new BulkDeleteContactsCommand(repo,
                List.of(c1.getId(), c2.getId()));
        cmd.execute();
        assertTrue(repo.findAll().isEmpty());

        cmd.undo();
        assertEquals(2, repo.findAll().size());
        assertTrue(repo.findById(c1.getId()).isPresent());
        assertTrue(repo.findById(c2.getId()).isPresent());

        cmd.execute(); // redo path: CommandManager re-invokes execute()
        assertTrue(repo.findAll().isEmpty());
    }

    // ========== Command Description ==========

    @Test
    void createCommandShouldHaveDescription() {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        CreateContactCommand cmd = new CreateContactCommand(repo, c);

        assertTrue(cmd.description().contains("Ivan"));
        assertTrue(cmd.description().contains("Petrenko"));
    }

    @Test
    void updateCommandShouldHaveDescription() {
        Contact original = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        repo.save(original);

        Contact updated = new Contact(original.getId(), "Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null,
                original.getCreatedAt(), java.time.LocalDateTime.now(), ContactStatus.ACTIVE);

        UpdateContactCommand cmd = new UpdateContactCommand(repo, updated);

        assertTrue(cmd.description().contains(original.getId().toString()));
    }

    @Test
    void deleteCommandShouldHaveDescription() {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("0671234567")),
                List.of(new Email("ivan@test.com")), null);
        DeleteContactCommand cmd = new DeleteContactCommand(repo, c);

        assertTrue(cmd.description().contains(c.getId().toString()));
    }
}
