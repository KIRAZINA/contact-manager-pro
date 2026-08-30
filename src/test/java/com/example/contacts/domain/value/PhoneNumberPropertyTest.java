package com.example.contacts.domain.value;

import com.example.contacts.exception.ValidationException;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.StringLength;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property-based tests for {@link PhoneNumber} normalization and validation.
 * Scope: domain layer only (per round-9 boundary).
 */
class PhoneNumberPropertyTest {

    @Property
    void normalizeStripsAllNonDigitAndNonLeadingPlusCharacters(@ForAll @StringLength(min = 0, max = 30) String raw) {
        String normalized = PhoneNumber.normalize(raw);
        // Only allowed: leading '+' then all digits.
        if (normalized.isEmpty()) return;
        assertTrue(normalized.charAt(0) == '+' || Character.isDigit(normalized.charAt(0)),
                "First char must be '+' or digit: " + normalized);
        for (int i = 1; i < normalized.length(); i++) {
            assertTrue(Character.isDigit(normalized.charAt(i)),
                    "Non-leading char must be a digit: " + normalized);
        }
    }

    @Property
    void normalizeIsIdempotent(@ForAll @StringLength(min = 0, max = 30) String raw) {
        String once  = PhoneNumber.normalize(raw);
        String twice = PhoneNumber.normalize(once);
        assertEquals(once, twice, "normalize should be idempotent");
    }

    @Property
    void validDigitStringOf7to20CharsRoundTrips(@ForAll @StringLength(min = 7, max = 20) String digits) {
        // All-digits input of legal length should construct and normalize to itself.
        // Use a digits-only string to satisfy PhoneNumber's regex-free constraints.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            sb.append(Character.isDigit(c) ? c : '0');
        }
        String canonical = sb.toString();
        if (canonical.length() < 7) return;

        PhoneNumber p = new PhoneNumber(canonical);
        assertEquals(canonical, p.normalized());
    }

    @Property
    void tooShortStringAfterNormalizeThrows(@ForAll @StringLength(min = 0, max = 6) String shortDigits) {
        // Build a string that has < 7 digits after normalization.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < shortDigits.length(); i++) {
            char c = shortDigits.charAt(i);
            sb.append(Character.isDigit(c) ? c : '1');
        }
        if (sb.length() >= 7) return; // skip inputs that would still be valid
        assertThrows(ValidationException.class, () -> new PhoneNumber(sb.toString()));
    }

    @Property
    void equalityIsConsistentWithNormalizedValue(@ForAll @StringLength(min = 7, max = 15) String digits) {
        // Two PhoneNumbers built from inputs that normalize to the same string should be equal.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            sb.append(Character.isDigit(c) ? c : '2');
        }
        if (sb.length() < 7) return;

        PhoneNumber a = new PhoneNumber(sb.toString());
        // Add whitespace/separators that normalize to the same value.
        PhoneNumber b = new PhoneNumber(" " + sb.charAt(0) + " " + sb.substring(1));
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }
}
