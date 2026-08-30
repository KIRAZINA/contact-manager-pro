package com.example.contacts.command;

import com.example.contacts.domain.entity.Contact;

/**
 * Centralizes the dedup key rule (round 9, decision 3): normalized email
 * if present, else normalized phone. Used identically by the within-file
 * and against-existing passes so the duplicate count means the same thing
 * regardless of which pass triggered.
 */
public final class DedupKeyExtractor {

    private DedupKeyExtractor() { }

    /** Returns the dedup key for a contact, or null if neither email nor phone is present. */
    public static String key(Contact contact) {
        var emails = contact.getEmails();
        if (!emails.isEmpty()) {
            return "email:" + emails.get(0).normalized();
        }
        var phones = contact.getPhones();
        if (!phones.isEmpty()) {
            return "phone:" + phones.get(0).normalized();
        }
        return null;
    }
}
