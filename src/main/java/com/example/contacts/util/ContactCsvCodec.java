package com.example.contacts.util;

import com.example.contacts.domain.value.Address;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.exception.ValidationException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Shared CSV codec for the bulk-import / export 5-field schema:
 * <pre>
 * firstName,lastName,phones,emails,address
 * </pre>
 *
 * phones and emails are pipe-delimited within their cell; address is a single
 * cell with the same pipe convention used by the Address value object
 * (street|city|region|postalCode|country, blank fields allowed).
 *
 * This codec operates at the string level. Construction of {@link PhoneNumber},
 * {@link Email}, and {@link Address} is left to the caller (e.g. via Contact's
 * constructor) so domain validation runs at one consistent point.
 */
public final class ContactCsvCodec {

    public static final String HEADER = "firstName,lastName,phones,emails,address";

    private static final int FIELD_COUNT = 5;

    private ContactCsvCodec() { }

    /** Raw row representation: every field is the unescaped cell text. */
    public record Row(String firstName, String lastName, String phonesRaw,
                      String emailsRaw, String addressRaw) { }

    /** Parses a single CSV line into a 5-field Row. Throws IllegalArgumentException on bad shape. */
    public static Row parseRow(String line) {
        List<String> cells = CsvUtil.parseLine(line);
        if (cells.size() < FIELD_COUNT) {
            throw new IllegalArgumentException(
                    "Bad CSV row: expected " + FIELD_COUNT + " fields, got " + cells.size());
        }
        return new Row(cells.get(0), cells.get(1), cells.get(2), cells.get(3), cells.get(4));
    }

    /** Encodes a row to its CSV line (no trailing newline). */
    public static String encodeRow(Row row) {
        List<String> cells = List.of(
                nullToEmpty(row.firstName()),
                nullToEmpty(row.lastName()),
                nullToEmpty(row.phonesRaw()),
                nullToEmpty(row.emailsRaw()),
                nullToEmpty(row.addressRaw())
        );
        return CsvUtil.joinEscaped(cells);
    }

    /** Convenience: split a pipe-delimited cell into trimmed non-empty parts. */
    public static List<String> splitMulti(String cell) {
        if (cell == null || cell.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String part : cell.split("\\|")) {
            if (!part.isBlank()) out.add(part.trim());
        }
        return out;
    }

    /** Convenience: join parts with a pipe. */
    public static String joinMulti(List<String> parts) {
        if (parts == null || parts.isEmpty()) return "";
        return String.join("|", parts);
    }

    /** Convert raw phone strings to PhoneNumber objects; throw ValidationException on bad input. */
    public static List<PhoneNumber> parsePhones(String cell) {
        List<PhoneNumber> out = new ArrayList<>();
        for (String raw : splitMulti(cell)) {
            out.add(new PhoneNumber(raw));
        }
        return out;
    }

    /** Convert raw email strings to Email objects; throw ValidationException on bad input. */
    public static List<Email> parseEmails(String cell) {
        List<Email> out = new ArrayList<>();
        for (String raw : splitMulti(cell)) {
            out.add(new Email(raw));
        }
        return out;
    }

    /**
     * Parse the address cell. Returns null if the cell is blank or all parts
     * are blank (Address is optional and the value object rejects fully-empty
     * addresses). Returns a constructed Address (which may still throw
     * ValidationException on length-cap violation) otherwise.
     */
    public static Address parseAddress(String cell) {
        if (cell == null || cell.isBlank()) return null;
        String[] parts = cell.split("\\|", -1);
        String street  = parts.length > 0 ? blankToNull(parts[0]) : null;
        String city    = parts.length > 1 ? blankToNull(parts[1]) : null;
        String region  = parts.length > 2 ? blankToNull(parts[2]) : null;
        String postal  = parts.length > 3 ? blankToNull(parts[3]) : null;
        String country = parts.length > 4 ? blankToNull(parts[4]) : null;
        if (street == null && city == null && region == null && postal == null && country == null) {
            return null;
        }
        return new Address(street, city, region, postal, country);
    }

    /** Serialize an Address back to its 5-field pipe form. Returns "" for null. */
    public static String encodeAddress(Address address) {
        if (address == null) return "";
        return String.join("|",
                nullSafe(address.street()),
                nullSafe(address.city()),
                nullSafe(address.region()),
                nullSafe(address.postalCode()),
                nullSafe(address.country()));
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }
}
