package com.example.contacts.command;

import com.example.contacts.domain.entity.Contact;

import java.util.List;

/**
 * Outcome of a bulk import. Always returned (never thrown) for completed imports.
 * The {@code accepted} list is the contacts persisted; {@code skippedRows} and
 * {@code duplicates} describe what was rejected and why.
 */
public final class ImportReport {

    public record RowSkip(int rowNumber, String reason) { }
    public record Duplicate(String matchKey, String matchedContactId) { }

    private final List<Contact> accepted;
    private final List<RowSkip> skippedRows;
    private final List<Duplicate> duplicatesWithinFile;
    private final List<Duplicate> duplicatesAgainstExisting;

    public ImportReport(List<Contact> accepted,
                        List<RowSkip> skippedRows,
                        List<Duplicate> duplicatesWithinFile,
                        List<Duplicate> duplicatesAgainstExisting) {
        this.accepted = List.copyOf(accepted);
        this.skippedRows = List.copyOf(skippedRows);
        this.duplicatesWithinFile = List.copyOf(duplicatesWithinFile);
        this.duplicatesAgainstExisting = List.copyOf(duplicatesAgainstExisting);
    }

    public List<Contact> getAccepted() { return accepted; }
    public List<RowSkip> getSkippedRows() { return skippedRows; }
    public List<Duplicate> getDuplicatesWithinFile() { return duplicatesWithinFile; }
    public List<Duplicate> getDuplicatesAgainstExisting() { return duplicatesAgainstExisting; }

    public int getAcceptedCount() { return accepted.size(); }
    public int getSkippedCount() { return skippedRows.size(); }
    public int getDuplicatesCount() { return duplicatesWithinFile.size() + duplicatesAgainstExisting.size(); }

    public int getTotalRowsSeen() {
        return accepted.size() + skippedRows.size()
                + duplicatesWithinFile.size() + duplicatesAgainstExisting.size();
    }

    /** User-facing one-line summary (printed to stdout and used in audit log detail). */
    public String summary() {
        return String.format(
                "accepted=%d, skipped=%d, duplicates=%d (within-file=%d, against-existing=%d)",
                accepted.size(), skippedRows.size(),
                getDuplicatesCount(), duplicatesWithinFile.size(),
                duplicatesAgainstExisting.size());
    }
}
