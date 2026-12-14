package com.example.contacts.service;

import com.example.contacts.command.*;
import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.enum_.ContactStatus;
import com.example.contacts.exception.ExportException;
import com.example.contacts.exception.ImportException;
import com.example.contacts.exception.ValidationException;
import com.example.contacts.repository.ContactRepository;
import com.example.contacts.util.ContactCsvCodec;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Application Service: facade for the controller.
 * Encapsulates work with the repository, commands, and CommandManager.
 */
public final class ContactService {

    private final ContactRepository repo;
    private final CommandManager commandManager;

    public ContactService(ContactRepository repo, CommandManager commandManager) {
        this.repo = repo;
        this.commandManager = commandManager;
    }

    // ---------- CRUD ----------

    public Contact createContact(Contact contact) {
        CreateContactCommand cmd = new CreateContactCommand(repo, contact);
        commandManager.executeCommand(cmd);
        return contact;
    }

    public Optional<Contact> findContact(UUID id) {
        return repo.findById(id);
    }

    /** Point-in-time snapshot from the revision journal (see ContactRepository). */
    public Optional<Contact> findContactAsOf(UUID id, LocalDateTime asOf) {
        return repo.findByIdAsOf(id, asOf);
    }

    public List<Contact> listContacts() {
        return repo.findAll();
    }

    public Contact updateContact(Contact newState) {
        UpdateContactCommand cmd = new UpdateContactCommand(repo, newState);
        commandManager.executeCommand(cmd);
        return newState;
    }

    public boolean deleteContact(Contact contact) {
        DeleteContactCommand cmd = new DeleteContactCommand(repo, contact);
        commandManager.executeCommand(cmd);
        return true;
    }

    // ---------- Archiving / restoration ----------

    public void archiveContact(Contact contact) {
        ArchiveContactCommand cmd = new ArchiveContactCommand(repo, contact);
        commandManager.executeCommand(cmd);
    }

    public void restoreContact(Contact contact) {
        RestoreContactCommand cmd = new RestoreContactCommand(repo, contact);
        commandManager.executeCommand(cmd);
    }

    // ---------- Undo/Redo ----------

    public boolean canUndo() {
        return commandManager.canUndo();
    }

    public boolean canRedo() {
        return commandManager.canRedo();
    }

    public void undo() {
        commandManager.undo();
    }

    public void redo() {
        commandManager.redo();
    }

    // ---------- Search / filter / sort ----------

    public List<Contact> fullTextSearch(String query) {
        return repo.fullTextSearch(query);
    }

    public List<Contact> filterByStatus(ContactStatus status) {
        return repo.filterByStatus(status);
    }

    public List<Contact> filterByCreatedDateRange(LocalDate from, LocalDate to) {
        return repo.filterByCreatedDateRange(from, to);
    }

    public List<Contact> sortContacts(Comparator<Contact> comparator) {
        return repo.findAll().stream().sorted(comparator).toList();
    }

    // ---------- Batch operations ----------

    public List<UUID> deleteContacts(List<UUID> ids) {
        BulkDeleteContactsCommand cmd = new BulkDeleteContactsCommand(repo, ids);
        commandManager.executeCommand(cmd);
        return cmd.deletedIds();
    }

    // ---------- Persistence ----------

    public void flush() {
        repo.flush();
    }

    public int getUndoStackSize() {
        return commandManager.getUndoStackSize();
    }

    public int getRedoStackSize() {
        return commandManager.getRedoStackSize();
    }

    // ---------- Bulk import / export ----------

    /**
     * Reads a CSV file at the given path, validates and dedups the rows, and
     * executes a single {@link BulkImportContactsCommand} for the accepted
     * batch. Returns the import report.
     *
     * <p>System-level failures (file missing, missing/empty header) throw
     * {@link ImportException}. Row-level validation failures and duplicates
     * do not throw — they appear in the returned report. An empty accepted
     * batch is a valid report with {@code accepted=0}, not a system failure.
     */
    public ImportReport importContacts(Path csvFile) {
        if (!Files.exists(csvFile)) {
            throw new ImportException("File not found: " + csvFile);
        }

        List<String> lines;
        try {
            lines = Files.readAllLines(csvFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ImportException("Failed to read file: " + csvFile, e);
        }
        return importLines(lines);
    }

    /**
     * Imports already-read CSV lines: evaluates the full validation/dedup
     * pipeline (see {@link #previewImport}) and commits the accepted batch
     * as a single command (one undo slot, one audit entry).
     */
    public ImportReport importLines(List<String> lines) {
        ImportReport report = previewImport(lines);
        BulkImportContactsCommand cmd = new BulkImportContactsCommand(repo, report.getAccepted(), report);
        commandManager.executeCommand(cmd);
        return report;
    }

    /**
     * Non-mutating dry-run of the import pipeline: identical header
     * validation, row parsing, and two-pass deduplication as a real import,
     * but writes nothing to the repository, pushes nothing to the
     * {@link CommandManager}, and emits no audit events.
     */
    public ImportReport previewImport(List<String> lines) {
        List<String> effective = new ArrayList<>(lines == null ? List.of() : lines);
        // Strip optional UTF-8 BOM on the very first line.
        if (!effective.isEmpty() && effective.get(0).startsWith("\uFEFF")) {
            effective.set(0, effective.get(0).substring(1));
        }

        if (effective.isEmpty()) {
            throw new ImportException("Empty file (no header)");
        }
        String header = effective.get(0).trim();
        if (!header.equalsIgnoreCase(ContactCsvCodec.HEADER)) {
            throw new ImportException("Missing or invalid header. Expected: "
                    + ContactCsvCodec.HEADER);
        }

        List<ImportReport.RowSkip> skippedRows = new ArrayList<>();
        List<Contact> accepted = new ArrayList<>();
        List<ImportReport.Duplicate> dupsWithin = new ArrayList<>();
        List<ImportReport.Duplicate> dupsAgainst = new ArrayList<>();

        Set<String> seenKeys = new HashSet<>();
        // Index of existing contacts for the against-existing pass.
        Map<String, String> existingKeyToId = BulkImportContactsCommand.indexByKey(repo.findAll());

        int rowNumber = 0; // header is row 0; data starts at row 1
        for (String line : effective.subList(1, effective.size())) {
            rowNumber++;
            if (line.isBlank()) continue;

            Contact contact;
            try {
                contact = parseRowToContact(line);
            } catch (ValidationException | IllegalArgumentException e) {
                skippedRows.add(new ImportReport.RowSkip(rowNumber, e.getMessage()));
                continue;
            }

            String key = DedupKeyExtractor.key(contact);
            // The Contact invariant guarantees key != null here, but stay null-safe.
            if (key == null) {
                skippedRows.add(new ImportReport.RowSkip(rowNumber, "no contact key (no phone/email)"));
                continue;
            }

            // A key is "claimed" by the first row in the file that carries it,
            // regardless of whether that row is accepted or rejected. Subsequent
            // rows with the same key are within-file duplicates.
            if (seenKeys.contains(key)) {
                dupsWithin.add(new ImportReport.Duplicate(key, "(earlier row in this file)"));
                continue;
            }
            // First occurrence: check against the existing DB.
            String existingId = existingKeyToId.get(key);
            if (existingId != null) {
                dupsAgainst.add(new ImportReport.Duplicate(key, existingId));
                seenKeys.add(key); // still claims the key for later rows
                continue;
            }

            seenKeys.add(key);
            accepted.add(contact);
        }

        return new ImportReport(accepted, skippedRows, dupsWithin, dupsAgainst);
    }

    private Contact parseRowToContact(String line) {
        ContactCsvCodec.Row row = ContactCsvCodec.parseRow(line);
        List<com.example.contacts.domain.value.PhoneNumber> phones = ContactCsvCodec.parsePhones(row.phonesRaw());
        List<com.example.contacts.domain.value.Email> emails = ContactCsvCodec.parseEmails(row.emailsRaw());
        com.example.contacts.domain.value.Address address = ContactCsvCodec.parseAddress(row.addressRaw());
        LocalDateTime now = LocalDateTime.now();
        return new Contact(UUID.randomUUID(), row.firstName(), row.lastName(),
                phones, emails, address, now, now, ContactStatus.ACTIVE);
    }

    /**
     * Writes all contacts to {@code destination} in the shared 5-field CSV
     * schema. Returns the number of contacts written.
     *
     * <p>Refuses to overwrite an existing file with the same path; this is
     * the same class of guard as the audit log rotation policy — never
     * silently destroy prior data on a write. Atomic via write-tmp + rename.
     */
    public int exportContacts(Path destination) {
        if (Files.exists(destination)) {
            throw new ExportException(destination + " already exists — move or delete it before exporting again");
        }

        List<Contact> all = repo.findAll();
        Path tmp = destination.resolveSibling(destination.getFileName().toString() + ".tmp");
        try (BufferedWriter writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
            writer.write(ContactCsvCodec.HEADER);
            writer.newLine();
            for (Contact contact : all) {
                ContactCsvCodec.Row row = new ContactCsvCodec.Row(
                        contact.getFirstName(),
                        contact.getLastName(),
                        ContactCsvCodec.joinMulti(contact.getPhones().stream()
                                .map(com.example.contacts.domain.value.PhoneNumber::normalized)
                                .collect(Collectors.toList())),
                        ContactCsvCodec.joinMulti(contact.getEmails().stream()
                                .map(com.example.contacts.domain.value.Email::normalized)
                                .collect(Collectors.toList())),
                        ContactCsvCodec.encodeAddress(contact.getAddress().orElse(null))
                );
                writer.write(ContactCsvCodec.encodeRow(row));
                writer.newLine();
            }
        } catch (IOException e) {
            throw new RuntimeException("Export write failed: " + tmp, e);
        }
        try {
            Files.move(tmp, destination, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new RuntimeException("Export rename failed: " + destination, e);
        }
        return all.size();
    }
}
