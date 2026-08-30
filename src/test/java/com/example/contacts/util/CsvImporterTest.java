package com.example.contacts.util;

import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.enum_.ContactStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * One-shot CSV importer used only at first-run migration. The CSV format
 * matches the legacy FileContactRepository schema (9 fields, pipe-delimited
 * phones/emails/address).
 */
class CsvImporterTest {

    @TempDir
    Path tempDir;

    @Test
    void readAllShouldParseLegacyCsvIntoContacts() throws IOException {
        Path csv = tempDir.resolve("contacts.csv");
        Files.writeString(csv, String.join("\n", List.of(
                "id,firstName,lastName,phones,emails,address,createdAt,updatedAt,status",
                "11111111-1111-1111-1111-111111111111,Ivan,Petrenko," +
                        "0671234567|0677654321,ivan@test.com," +
                        "Khreshchatyk|Kyiv|Kyiv|01001|Ukraine," +
                        "2026-01-01T10:00,2026-01-01T10:00,ACTIVE",
                "22222222-2222-2222-2222-222222222222,Petro,Ivanenko," +
                        "0509876543,,," +
                        "2026-01-02T11:00,2026-01-02T11:00,ARCHIVED"
        )));

        List<Contact> result = CsvImporter.readAll(csv);

        assertEquals(2, result.size());

        Contact ivan = result.get(0);
        assertEquals("Ivan", ivan.getFirstName());
        assertEquals("Petrenko", ivan.getLastName());
        assertEquals(2, ivan.getPhones().size());
        assertEquals(1, ivan.getEmails().size());
        assertTrue(ivan.getAddress().isPresent());
        assertEquals("Kyiv", ivan.getAddress().get().city());
        assertEquals(ContactStatus.ACTIVE, ivan.getStatus());

        Contact petro = result.get(1);
        assertEquals(ContactStatus.ARCHIVED, petro.getStatus());
        assertTrue(petro.getEmails().isEmpty());
        assertTrue(petro.getAddress().isEmpty());
    }

    @Test
    void readAllShouldReturnEmptyListForHeaderOnlyFile() throws IOException {
        Path csv = tempDir.resolve("header-only.csv");
        Files.writeString(csv, "id,firstName,lastName,phones,emails,address,createdAt,updatedAt,status\n");

        assertTrue(CsvImporter.readAll(csv).isEmpty());
    }

    @Test
    void readAllShouldThrowOnMalformedRow() throws IOException {
        Path csv = tempDir.resolve("bad.csv");
        Files.writeString(csv, "id,firstName\nfoo,bar\n");

        assertThrows(IllegalArgumentException.class, () -> CsvImporter.readAll(csv));
    }
}
