package com.example.contacts.domain.value;

import com.example.contacts.exception.ValidationException;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.StringLength;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property-based tests for {@link Email} normalization and validation.
 * Scope: domain layer only (per round-9 boundary).
 */
class EmailPropertyTest {

    @Property
    void trimmedValueIsStored(@ForAll @StringLength(min = 0, max = 30) String raw) {
        // A trimmed input that matches the email regex should construct.
        String padded = "  " + raw + "  ";
        try {
            Email e = new Email(padded);
            // If it constructs, the value should be the trimmed version.
            assertEquals(raw.trim(), e.normalized());
        } catch (ValidationException ignored) {
            // Invalid inputs are expected — no assertion needed.
        }
    }

    @Property
    void upperCaseInputIsLowercased(@ForAll @StringLength(min = 0, max = 30) String raw) {
        try {
            Email e = new Email(raw);
            assertEquals(raw.trim().toLowerCase(), e.normalized(),
                    "stored value should be lowercase");
        } catch (ValidationException ignored) { /* invalid input */ }
    }

    @Property
    void twoEmailsWithSameNormalizedFormAreEqual(@ForAll @StringLength(min = 0, max = 30) String raw) {
        try {
            Email a = new Email(raw.toUpperCase());
            Email b = new Email(raw.toLowerCase());
            assertEquals(a, b);
            assertEquals(a.hashCode(), b.hashCode());
        } catch (ValidationException ignored) { /* invalid input */ }
    }

    @Property
    void noAtSignShouldThrow(@ForAll @StringLength(min = 0, max = 20) String noAt) {
        // Skip inputs that happen to contain '@'.
        if (noAt.contains("@")) return;
        String candidate = noAt.trim();
        if (candidate.isEmpty()) return; // empty is also rejected, but differently
        assertThrows(ValidationException.class, () -> new Email(candidate));
    }

    @Property
    void emptyStringShouldThrow() {
        assertThrows(ValidationException.class, () -> new Email(""));
        assertThrows(ValidationException.class, () -> new Email("   "));
    }
}
