package com.example.contacts.service;

import com.example.contacts.command.ImportReport;
import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.value.Address;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.exception.ExportException;
import com.example.contacts.repository.SqliteContactRepository;
import com.example.contacts.util.ContactCsvCodec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ContactServiceExportTest {

    @TempDir
    Path tempDir;

    private SqliteContactRepository repo;
    private CommandManager commandManager;
    private ContactService service;

    @BeforeEach
    void setup() {
        repo = new SqliteContactRepository(tempDir.resolve("export-test.db").toString());
        commandManager = new CommandManager();
        service = new ContactService(repo, commandManager);
    }

    @AfterEach
    void tearDown() {
        if (repo != null) repo.close();
    }

    @Test
    void emptyDbShouldWriteHeaderOnlyFile() throws IOException {
        Path destination = tempDir.resolve("empty-export.csv");
        int written = service.exportContacts(destination);

        assertEquals(0, written);
        String content = Files.readString(destination);
        assertEquals(ContactCsvCodec.HEADER + System.lineSeparator(), content);
    }

    @Test
    void populatedDbShouldWriteHeaderAndRows() throws IOException {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("+380671234567")),
                List.of(new Email("ivan@test.com")),
                new Address("Khreshchatyk", "Kyiv", "Kyiv", "01001", "Ukraine"));
        repo.save(c);

        Path destination = tempDir.resolve("export.csv");
        int written = service.exportContacts(destination);
        assertEquals(1, written);

        List<String> lines = Files.readAllLines(destination);
        assertEquals(2, lines.size());
        assertEquals(ContactCsvCodec.HEADER, lines.get(0));

        ContactCsvCodec.Row row = ContactCsvCodec.parseRow(lines.get(1));
        assertEquals("Ivan", row.firstName());
        assertEquals("Petrenko", row.lastName());
        assertEquals("+380671234567", row.phonesRaw());
        assertEquals("ivan@test.com", row.emailsRaw());
        assertTrue(row.addressRaw().contains("Kyiv"));
    }

    @Test
    void exportThenReimportShouldBeRoundTripCompatible() throws IOException {
        // Seed several contacts covering phones, emails, and address.
        Contact c1 = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("+380671234567")),
                List.of(new Email("ivan@test.com")), null);
        Contact c2 = Contact.createNew("Anna", "Koval",
                List.of(new PhoneNumber("+380931112233")),
                List.of(new Email("anna@example.com")),
                new Address("Shevchenka", "Lviv", "Lviv", "79000", "Ukraine"));
        repo.save(c1);
        repo.save(c2);

        Path exported = tempDir.resolve("roundtrip.csv");
        service.exportContacts(exported);

        // Round-trip: delete originals, re-import.
        repo.deleteAllById(List.of(c1.getId(), c2.getId()));
        assertEquals(0, repo.findAll().size());

        ImportReport report = service.importContacts(exported);
        assertEquals(2, report.getAcceptedCount(), "round-trip should accept both rows");
        assertEquals(2, repo.findAll().size());
    }

    @Test
    void overwritingExistingFileShouldThrow() throws IOException {
        Path destination = tempDir.resolve("dup.csv");
        Files.writeString(destination, "pre-existing\n");
        assertThrows(ExportException.class, () -> service.exportContacts(destination));
    }
}
