package com.example.contacts.command;

import com.example.contacts.domain.entity.Contact;
import com.example.contacts.repository.ContactRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Deletes a batch of contacts by id in a single repository call and remembers
 * the deleted contacts so {@link #undo()} can restore the whole batch.
 * One command consumes one undo/redo slot regardless of batch size, and
 * produces one audit log entry. Only ids that actually exist in the
 * repository are snapshotted (and therefore counted/restored).
 */
public final class BulkDeleteContactsCommand implements Command {

    private final ContactRepository repo;
    private final List<UUID> ids;
    private final List<Contact> deletedContacts = new ArrayList<>();
    private boolean executed = false;

    public BulkDeleteContactsCommand(ContactRepository repo, List<UUID> ids) {
        this.repo = Objects.requireNonNull(repo);
        this.ids = (ids == null) ? List.of()
                : ids.stream().filter(Objects::nonNull).distinct().toList();
    }

    @Override
    public void execute() {
        if (executed) return;
        deletedContacts.clear();
        for (UUID id : ids) {
            repo.findById(id).ifPresent(deletedContacts::add);
        }
        List<UUID> snapshotIds = deletedContacts.stream().map(Contact::getId).toList();
        repo.deleteAllById(snapshotIds);
        executed = true;
    }

    @Override
    public void undo() {
        if (!executed) return;
        if (!deletedContacts.isEmpty()) {
            repo.saveAll(deletedContacts);
        }
        executed = false;
    }

    @Override
    public String description() {
        return "Bulk-deleting " + deletedContacts.size() + " contact(s)";
    }

    /** Number of contacts actually deleted by the last {@link #execute()}. */
    public int deletedCount() {
        return deletedContacts.size();
    }

    /** Ids of the contacts actually deleted by the last {@link #execute()}. */
    public List<UUID> deletedIds() {
        return deletedContacts.stream().map(Contact::getId).toList();
    }
}
