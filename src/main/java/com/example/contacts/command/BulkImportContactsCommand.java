package com.example.contacts.command;

import com.example.contacts.domain.entity.Contact;
import com.example.contacts.repository.ContactRepository;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Persists a pre-validated batch of contacts in a single repository call and
 * remembers what it persisted so {@link #undo()} can remove the whole batch
 * atomically. One command consumes one undo/redo slot regardless of batch
 * size, and produces one audit log entry with the import report summary.
 *
 * The validation, dedup, and parsing work happens upstream in the service
 * layer; by the time a command is constructed, {@code contacts} is the final
 * accepted list and {@code report} describes what was rejected.
 */
public final class BulkImportContactsCommand implements Command {

    private final ContactRepository repo;
    private final List<Contact> contacts;
    private final ImportReport report;
    private boolean executed = false;

    public BulkImportContactsCommand(ContactRepository repo,
                                     List<Contact> contacts,
                                     ImportReport report) {
        this.repo = Objects.requireNonNull(repo);
        this.contacts = List.copyOf(Objects.requireNonNull(contacts));
        this.report = Objects.requireNonNull(report);
    }

    @Override
    public void execute() {
        if (executed) return;
        repo.saveAll(contacts);
        executed = true;
    }

    @Override
    public void undo() {
        if (!executed) return;
        List<UUID> ids = contacts.stream().map(Contact::getId).toList();
        repo.deleteAllById(ids);
        executed = false;
    }

    @Override
    public String description() {
        return "Bulk-importing " + report.summary();
    }

    public ImportReport getReport() {
        return report;
    }

    /**
     * Dedup helper: returns the set of dedup keys for a collection of contacts
     * (ignoring any contact that has no key, which by the Contact invariant
     * is none — but the helper stays null-safe).
     */
    public static Set<String> keysFor(List<Contact> contacts) {
        Set<String> keys = new HashSet<>();
        for (Contact c : contacts) {
            String k = DedupKeyExtractor.key(c);
            if (k != null) keys.add(k);
        }
        return keys;
    }

    /**
     * Pre-compute a map of dedup key -> existing contact id, for use by the
     * against-existing dedup pass. Built once over the full repo snapshot.
     */
    public static Map<String, String> indexByKey(List<Contact> existing) {
        Map<String, String> index = new HashMap<>();
        for (Contact c : existing) {
            String k = DedupKeyExtractor.key(c);
            if (k != null) {
                index.putIfAbsent(k, c.getId().toString());
            }
        }
        return index;
    }
}
