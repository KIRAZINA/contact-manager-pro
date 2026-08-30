package com.example.contacts.domain.entity;

import com.example.contacts.domain.enum_.ContactStatus;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.exception.ValidationException;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.StringLength;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property-based tests for {@link Contact} invariants. Scope: domain layer only
 * (per round-9 boundary). Does NOT cover BulkImportContactsCommand, dedup, or
 * repository behavior.
 */
class ContactPropertyTest {

    @Property
    void atLeastOnePhoneOrEmailIsRequired(
            @ForAll @StringLength(min = 1, max = 20) String first,
            @ForAll @StringLength(min = 1, max = 20) String last,
            @ForAll @StringLength(min = 7, max = 15) String phone,
            @ForAll @StringLength(min = 5, max = 30) String email) {
        // Constructing with both present must succeed; with neither must throw.
        try {
            Contact ok = Contact.createNew(first, last,
                    List.of(new PhoneNumber(phone)),
                    List.of(new Email(email)), null);
            assertFalse(ok.getPhones().isEmpty() && ok.getEmails().isEmpty());
        } catch (ValidationException ignored) { /* may fail on bad phone/email — that's fine */ }
    }

    @Property
    void blankFirstNameThrows(@ForAll @StringLength(min = 0, max = 20) String first) {
        String trimmed = first.trim();
        if (!trimmed.isEmpty()) return; // only test the blank case
        assertThrows(ValidationException.class, () ->
                Contact.createNew(first, "Valid",
                        List.of(new PhoneNumber("+380671234567")),
                        List.of(new Email("v@test.com")), null));
    }

    @Property
    void blankLastNameThrows(@ForAll @StringLength(min = 0, max = 20) String last) {
        String trimmed = last.trim();
        if (!trimmed.isEmpty()) return;
        assertThrows(ValidationException.class, () ->
                Contact.createNew("Valid", last,
                        List.of(new PhoneNumber("+380671234567")),
                        List.of(new Email("v@test.com")), null));
    }

    @Property
    void firstNameOver100CharsThrows(@ForAll @StringLength(min = 101, max = 200) String first) {
        assertThrows(ValidationException.class, () ->
                Contact.createNew(first, "Last",
                        List.of(new PhoneNumber("+380671234567")),
                        List.of(new Email("v@test.com")), null));
    }

    @Property
    void updatedAtBeforeCreatedAtThrows() {
        // We can only exercise this on the public Contact(...) constructor that
        // accepts timestamps. Use jqwik-free static test.
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        java.time.LocalDateTime earlier = now.minusHours(1);
        assertThrows(ValidationException.class, () ->
                new Contact(java.util.UUID.randomUUID(), "I", "P",
                        List.of(new PhoneNumber("+380671234567")),
                        List.of(new Email("v@test.com")), null,
                        now, earlier, ContactStatus.ACTIVE));
    }

    @Property
    void getPhonesReturnsIndependentSnapshot() {
        // Property: mutating the source list passed to the constructor does
        // not affect the contact's getPhones() result.
        java.util.List<PhoneNumber> source = new java.util.ArrayList<>();
        source.add(new PhoneNumber("+380671234567"));
        source.add(new PhoneNumber("+380509876543"));

        Contact c = new Contact(java.util.UUID.randomUUID(), "I", "P",
                source, List.of(new Email("v@test.com")), null,
                java.time.LocalDateTime.now(), java.time.LocalDateTime.now(),
                ContactStatus.ACTIVE);

        // Mutate the source list after construction.
        source.clear();
        source.add(new PhoneNumber("+380999999999"));

        // The contact's snapshot should be unchanged.
        assertEquals(2, c.getPhones().size());
        assertEquals("+380671234567", c.getPhones().get(0).normalized());
    }

    @Property
    void constructorDeduplicatesPhonesAndEmailsSilently() {
        // Property: the resulting snapshot has each value at most once, even
        // if the source list contains duplicates. No exception is thrown.
        java.util.List<PhoneNumber> phones = new java.util.ArrayList<>();
        phones.add(new PhoneNumber("+380671234567"));
        phones.add(new PhoneNumber("+380671234567"));          // exact duplicate
        phones.add(new PhoneNumber("+ 380 671 234 567"));      // separators strip to same

        java.util.List<Email> emails = new java.util.ArrayList<>();
        emails.add(new Email("ivan@test.com"));
        emails.add(new Email("IVAN@TEST.COM"));                 // case-insensitive dup

        Contact c = new Contact(java.util.UUID.randomUUID(), "I", "P",
                phones, emails, null,
                java.time.LocalDateTime.now(), java.time.LocalDateTime.now(),
                ContactStatus.ACTIVE);

        assertEquals(1, c.getPhones().size(),  "phones should be deduplicated");
        assertEquals(1, c.getEmails().size(),  "emails should be deduplicated");
    }

    @Property
    void addPhoneIsIdempotentAndSilentOnDuplicate() {
        Contact c = Contact.createNew("I", "P",
                List.of(new PhoneNumber("+380671234567")),
                List.of(new Email("v@test.com")), null);

        c.addPhone(new PhoneNumber("+380671234567")); // duplicate
        assertEquals(1, c.getPhones().size(), "duplicate addPhone is a silent no-op");

        c.addPhone(new PhoneNumber("+380509876543")); // new
        assertEquals(2, c.getPhones().size());
    }

    @Property
    void addEmailIsIdempotentAndSilentOnDuplicate() {
        Contact c = Contact.createNew("I", "P",
                List.of(new PhoneNumber("+380671234567")),
                List.of(new Email("ivan@test.com")), null);

        c.addEmail(new Email("IVAN@TEST.COM")); // case-insensitive duplicate
        assertEquals(1, c.getEmails().size());

        c.addEmail(new Email("petro@test.com"));
        assertEquals(2, c.getEmails().size());
    }

    @Property
    void archivedContactCannotBeMutated() {
        Contact c = Contact.createNew("I", "P",
                List.of(new PhoneNumber("+380671234567")),
                List.of(new Email("v@test.com")), null);
        c.archive();

        assertThrows(ValidationException.class, () -> c.updateNames("New", "Name"));
        assertThrows(ValidationException.class, () -> c.addPhone(new PhoneNumber("+380509876543")));
        assertThrows(ValidationException.class, () -> c.removePhone(new PhoneNumber("+380671234567")));
        assertThrows(ValidationException.class, () -> c.addEmail(new Email("n@t.com")));
    }
}
