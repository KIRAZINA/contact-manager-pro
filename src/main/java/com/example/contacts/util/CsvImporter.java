package com.example.contacts.util;

import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.enum_.ContactStatus;
import com.example.contacts.domain.value.Address;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.exception.ValidationException;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * One-shot CSV importer for the legacy {@code contacts.csv} schema produced by
 * the previous {@code FileContactRepository}. Used only at first-run migration;
 * the file is renamed to {@code .bak} on success so the importer never runs again.
 *
 * <p>Schema (9 fields, pipe-delimited phones/emails/address):
 * <pre>
 * id,firstName,lastName,phones,emails,address,createdAt,updatedAt,status
 * </pre>
 */
public final class CsvImporter {

    private CsvImporter() { }

    public static List<Contact> readAll(Path csvFile) throws IOException {
        List<Contact> result = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(csvFile, StandardCharsets.UTF_8)) {
            String line;
            boolean first = true;
            while ((line = reader.readLine()) != null) {
                if (first) {
                    first = false;
                    if (line.trim().toLowerCase().startsWith("id,")) continue;
                }
                if (line.trim().isEmpty()) continue;
                result.add(parseContact(line));
            }
        }
        return result;
    }

    private static Contact parseContact(String line) {
        List<String> cells = CsvUtil.parseLine(line);
        if (cells.size() < 9) {
            throw new IllegalArgumentException(
                    "Bad CSV row: expected 9 fields, got " + cells.size());
        }
        UUID id = UUID.fromString(cells.get(0));
        String firstName = cells.get(1);
        String lastName = cells.get(2);
        List<PhoneNumber> phones = splitValues(cells.get(3), PhoneNumber::new);
        List<Email> emails       = splitValues(cells.get(4), Email::new);
        Address address          = parseAddress(cells.get(5));
        LocalDateTime createdAt  = LocalDateTime.parse(cells.get(6));
        LocalDateTime updatedAt  = LocalDateTime.parse(cells.get(7));
        ContactStatus status     = ContactStatus.valueOf(cells.get(8));
        return new Contact(id, firstName, lastName, phones, emails, address,
                           createdAt, updatedAt, status);
    }

    private static <T> List<T> splitValues(String cell, java.util.function.Function<String, T> factory) {
        if (cell == null || cell.isEmpty()) return List.of();
        List<T> out = new ArrayList<>();
        for (String part : cell.split("\\|")) {
            if (!part.isEmpty()) out.add(factory.apply(part));
        }
        return out;
    }

    private static Address parseAddress(String cell) {
        if (cell == null || cell.isEmpty()) return null;
        String[] parts = cell.split("\\|", -1);
        String street  = parts.length > 0 && !parts[0].isEmpty() ? parts[0] : null;
        String city    = parts.length > 1 && !parts[1].isEmpty() ? parts[1] : null;
        String region  = parts.length > 2 && !parts[2].isEmpty() ? parts[2] : null;
        String postal  = parts.length > 3 && !parts[3].isEmpty() ? parts[3] : null;
        String country = parts.length > 4 && !parts[4].isEmpty() ? parts[4] : null;
        try {
            return new Address(street, city, region, postal, country);
        } catch (ValidationException e) {
            return null;
        }
    }
}
