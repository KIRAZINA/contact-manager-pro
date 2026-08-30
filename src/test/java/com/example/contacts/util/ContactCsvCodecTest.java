package com.example.contacts.util;

import com.example.contacts.domain.value.Address;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.exception.ValidationException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for the shared 5-field CSV codec used by bulk import and export.
 */
class ContactCsvCodecTest {

    @Test
    void parseRowShouldDecodeFiveFieldLine() {
        String line = "Ivan,Petrenko,+380671234567|0677654321,ivan@test.com,Kyiv|UA";
        ContactCsvCodec.Row row = ContactCsvCodec.parseRow(line);

        assertEquals("Ivan", row.firstName());
        assertEquals("Petrenko", row.lastName());
        assertEquals("+380671234567|0677654321", row.phonesRaw());
        assertEquals("ivan@test.com", row.emailsRaw());
        assertEquals("Kyiv|UA", row.addressRaw());
    }

    @Test
    void parseRowShouldThrowOnFewerThanFiveFields() {
        assertThrows(IllegalArgumentException.class,
                () -> ContactCsvCodec.parseRow("Ivan,Petrenko,+380671234567"));
    }

    @Test
    void encodeRowShouldRoundTrip() {
        ContactCsvCodec.Row row = new ContactCsvCodec.Row(
                "Ivan", "Petrenko", "+380671234567", "ivan@test.com", "Kyiv|UA|Kyiv|01001|Ukraine");
        String encoded = ContactCsvCodec.encodeRow(row);

        ContactCsvCodec.Row decoded = ContactCsvCodec.parseRow(encoded);
        assertEquals(row.firstName(), decoded.firstName());
        assertEquals(row.lastName(), decoded.lastName());
        assertEquals(row.phonesRaw(), decoded.phonesRaw());
        assertEquals(row.emailsRaw(), decoded.emailsRaw());
        assertEquals(row.addressRaw(), decoded.addressRaw());
    }

    @Test
    void parseAddressShouldReturnNullForAllBlankFields() {
        // All parts blank after split: codec should treat as no address.
        assertNull(ContactCsvCodec.parseAddress("   |   |   |   |   "));
        assertNull(ContactCsvCodec.parseAddress(""));
        assertNull(ContactCsvCodec.parseAddress(null));
    }

    @Test
    void parsePhonesShouldConstructValidPhoneNumbers() {
        List<PhoneNumber> phones = ContactCsvCodec.parsePhones("+380671234567|0677654321");
        assertEquals(2, phones.size());
        assertEquals("+380671234567", phones.get(0).normalized());
    }

    @Test
    void parsePhonesShouldThrowOnInvalid() {
        assertThrows(ValidationException.class,
                () -> ContactCsvCodec.parsePhones("+380671234567|123")); // 123 is too short
    }

    @Test
    void parseEmailsShouldConstructValidEmails() {
        List<Email> emails = ContactCsvCodec.parseEmails("ivan@test.com|Anna@Example.com");
        assertEquals(2, emails.size());
        assertEquals("ivan@test.com", emails.get(0).normalized());
        assertEquals("anna@example.com", emails.get(1).normalized()); // lowercased
    }

    @Test
    void encodeAddressShouldHandleNull() {
        assertEquals("", ContactCsvCodec.encodeAddress(null));
    }
}
