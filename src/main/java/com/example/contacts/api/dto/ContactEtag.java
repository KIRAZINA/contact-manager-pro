package com.example.contacts.api.dto;

import com.example.contacts.domain.entity.Contact;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.stream.Collectors;

/**
 * Deterministic strong ETag per contact: SHA-256 hex of
 * {@code id|updatedAt|status|firstName|lastName|phones|emails|address}
 * (phones/emails comma-joined normalized values, address comma-joined
 * fields with absent fields as empty strings). Any field change — including
 * a {@code touch()} timestamp bump — rotates the ETag.
 */
public final class ContactEtag {

    private ContactEtag() { }

    public static String compute(Contact contact) {
        String phones = contact.getPhones().stream()
                .map(p -> p.normalized()).collect(Collectors.joining(","));
        String emails = contact.getEmails().stream()
                .map(e -> e.normalized()).collect(Collectors.joining(","));
        String address = contact.getAddress()
                .map(a -> String.join(",",
                        nullToEmpty(a.street()), nullToEmpty(a.city()), nullToEmpty(a.region()),
                        nullToEmpty(a.postalCode()), nullToEmpty(a.country())))
                .orElse("");
        String canonical = String.join("|",
                contact.getId().toString(),
                contact.getUpdatedAt().toString(),
                contact.getStatus().name(),
                contact.getFirstName(),
                contact.getLastName(),
                phones,
                emails,
                address);
        return sha256Hex(canonical);
    }

    /** Quoted header form, e.g. {@code "abc123..."}. */
    public static String headerValue(Contact contact) {
        return "\"" + compute(contact) + "\"";
    }

    /** Strips an optional weak-validator prefix and surrounding quotes. */
    public static String stripQuotes(String etag) {
        if (etag == null) return null;
        String v = etag.trim();
        if (v.startsWith("W/")) v = v.substring(2).trim();
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1);
        }
        return v;
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
