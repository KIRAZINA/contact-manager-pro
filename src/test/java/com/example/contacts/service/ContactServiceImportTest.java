package com.example.contacts.service;

import com.example.contacts.command.ImportReport;
import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.exception.ExportException;
import com.example.contacts.exception.ImportException;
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

class ContactServiceImportTest {

    @TempDir
    Path tempDir;

    private SqliteContactRepository repo;
    private CommandManager commandManager;
    private ContactService service;

    @BeforeEach
    void setup() {
        repo = new SqliteContactRepository(tempDir.resolve("import-service.db").toString());
        commandManager = new CommandManager();
        service = new ContactService(repo, commandManager);
    }

    @AfterEach
    void tearDown() {
        if (repo != null) repo.close();
    }

    private Path writeCsv(String content) throws IOException {
        Path p = tempDir.resolve("input-" + System.nanoTime() + ".csv");
        Files.writeString(p, content);
        return p;
    }

    // ========== System-level failures (ImportException) ==========

    @Test
    void missingFileShouldThrowImportException() {
        Path missing = tempDir.resolve("does-not-exist.csv");
        assertThrows(ImportException.class, () -> service.importContacts(missing));
    }

    @Test
    void missingHeaderShouldThrowImportException() throws IOException {
        Path csv = writeCsv("Ivan,Petrenko,+380671234567,ivan@test.com,\n");
        assertThrows(ImportException.class, () -> service.importContacts(csv));
    }

    @Test
    void emptyFileShouldThrowImportException() throws IOException {
        Path csv = writeCsv("");
        assertThrows(ImportException.class, () -> service.importContacts(csv));
    }

    // ========== Skip-and-report ==========

    @Test
    void allRowsRejectedShouldReturnEmptyReportWithoutThrowing() throws IOException {
        // Every row has a bad email — Contact invariant doesn't reject here,
        // but Email constructor does. They land in skippedRows.
        Path csv = writeCsv(String.join("\n", List.of(
                "firstName,lastName,phones,emails,address",
                "Ivan,Petrenko,+380671234567,not-an-email,",
                "Petro,Ivanenko,+380509876543,also-bad,"
        )));
        ImportReport report = service.importContacts(csv);

        assertEquals(0, report.getAcceptedCount());
        assertEquals(2, report.getSkippedCount());
        assertEquals(0, report.getDuplicatesCount());
        assertEquals(0, repo.findAll().size());
    }

    // ========== Hand-traced duplicate example ==========

    @Test
    void handTracedFiveRowExampleShouldMatchExpectedCounts() throws IOException {
        // Pre-seed: contact A (ivan@test.com / +380671234567) and
        //           contact B (petro@test.com / +380509876543) already in DB.
        Contact a = Contact.createNew("A", "Existing",
                List.of(new PhoneNumber("+380671234567")),
                List.of(new Email("ivan@test.com")), null);
        Contact b = Contact.createNew("B", "Existing",
                List.of(new PhoneNumber("+380509876543")),
                List.of(new Email("petro@test.com")), null);
        repo.save(a);
        repo.save(b);

        // 5-row CSV:
        //  row 1: Ivan  — duplicates A (against-existing)
        //  row 2: Ivan  — duplicates row 1 (within-file)
        //  row 3: Petro — duplicates B (against-existing)
        //  row 4: Anna  — accepted
        //  row 5: Anna  — duplicates row 4 (within-file)
        Path csv = writeCsv(String.join("\n", List.of(
                "firstName,lastName,phones,emails,address",
                "Ivan,Petrenko,+380671234567,ivan@test.com,",
                "Ivan,Petrenko,+380671234567,ivan@test.com,",
                "Petro,Ivanenko,+380509876543,petro@test.com,",
                "Anna,Koval,+380931112233,anna@test.com,",
                "Anna,Koval,+380931112233,anna@test.com,"
        )));

        ImportReport report = service.importContacts(csv);

        assertEquals(1, report.getAcceptedCount(),         "only Anna should be accepted");
        assertEquals(0, report.getSkippedCount(),           "no row-level validation failures");
        assertEquals(2, report.getDuplicatesWithinFile().size(),  "rows 2 and 5 are within-file dupes");
        assertEquals(2, report.getDuplicatesAgainstExisting().size(), "rows 1 and 3 are against-existing dupes");
        assertEquals(4, report.getDuplicatesCount(),         "2+2 total duplicates");

        // DB state: A, B, Anna = 3 contacts.
        assertEquals(3, repo.findAll().size());

        // The accepted contact (Anna) is in the repo.
        assertTrue(repo.findAll().stream()
                .anyMatch(c -> "Anna".equals(c.getFirstName()) && "Koval".equals(c.getLastName())));
        // The four duplicates are NOT in the repo.
        assertEquals(1, repo.findAll().stream()
                .filter(c -> "Anna".equals(c.getFirstName()))
                .count());
    }

    // ========== Single-row happy path with undo ==========

    @Test
    void singleRowImportShouldBeUndoable() throws IOException {
        Path csv = writeCsv(String.join("\n", List.of(
                "firstName,lastName,phones,emails,address",
                "Ivan,Petrenko,+380671234567,ivan@test.com,Kyiv|UA"
        )));

        ImportReport report = service.importContacts(csv);
        assertEquals(1, report.getAcceptedCount());
        assertEquals(1, repo.findAll().size());

        service.undo();
        assertEquals(0, repo.findAll().size());

        service.redo();
        assertEquals(1, repo.findAll().size());
    }

    @Test
    void shortRowShouldBeRecordedAsSkipRatherThanThrowing() throws IOException {
        Path csv = writeCsv(String.join("\n", List.of(
                "firstName,lastName,phones,emails,address",
                "Ivan,Petrenko,+380671234567",                              // only 3 of 5 columns
                "Anna,Koval,+380931112233,anna@test.com,"                   // valid row
        )));

        ImportReport report = assertDoesNotThrow(() -> service.importContacts(csv));

        assertEquals(1, report.getAcceptedCount());
        assertEquals(1, report.getSkippedCount());
        assertEquals(1, report.getSkippedRows().get(0).rowNumber());
        assertEquals(0, report.getDuplicatesCount());
        assertEquals(1, repo.findAll().size());
        assertEquals("Anna", repo.findAll().get(0).getFirstName());
    }

    // ========== Export round-trip ==========

    @Test
    void exportShouldRefuseToOverwriteExistingFile() throws IOException {
        // Seed one contact so export has something to do.
        repo.save(Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("+380671234567")),
                List.of(new Email("ivan@test.com")), null));

        Path destination = tempDir.resolve("export-out.csv");
        // First export: success.
        int written = service.exportContacts(destination);
        assertEquals(1, written);
        assertTrue(Files.exists(destination));

        // Second export to the same path: must refuse, not overwrite.
        assertThrows(ExportException.class, () -> service.exportContacts(destination));

        // The file content from the first export is unchanged (still 1 contact).
        String content = Files.readString(destination);
        assertTrue(content.contains("Ivan,Petrenko"));
    }
}
