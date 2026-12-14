package com.example.contacts.view;

import com.example.contacts.command.ImportReport;
import com.example.contacts.controller.ContactController;
import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.enum_.ContactStatus;
import com.example.contacts.domain.factory.ContactFactory;
import com.example.contacts.domain.value.Address;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.exception.ExportException;
import com.example.contacts.exception.ImportException;
import com.example.contacts.exception.ValidationException;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Scanner;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Console interface for user interaction.
 */
public final class ConsoleView {

    private final Scanner scanner = new Scanner(System.in);
    private final ContactController controller;

    public ConsoleView(ContactController controller) {
        this.controller = controller;
    }

    public void start() {
        System.out.println("=== Contact Manager Pro ===");
        boolean running = true;
        while (running) {
            showMenu();
            if (!scanner.hasNextLine()) {
                System.out.println();
                break;
            }
            String cmd = scanner.nextLine().trim().toLowerCase();
            try {
                switch (cmd) {
                    case "1" -> addContact();
                    case "2" -> listContacts();
                    case "3" -> searchContacts();
                    case "4" -> deleteContact();
                    case "5" -> archiveContact();
                    case "6" -> restoreContact();
                    case "7" -> undo();
                    case "8" -> redo();
                    case "9" -> running = false;
                    case "u" -> editContact();
                    case "f" -> filterContacts();
                    case "s" -> sortContacts();
                    case "b" -> batchDeleteContacts();
                    case "i" -> importContacts();
                    case "e" -> exportContacts();
                    default -> System.out.println("Unknown command");
                }
            } catch (ValidationException | IllegalArgumentException | DateTimeParseException e) {
                System.out.println("Error: " + e.getMessage());
            } catch (NoSuchElementException e) {
                // stdin EOF reached mid-prompt: exit the menu loop gracefully.
                running = false;
            }
        }
        System.out.println("Exit...");
    }

    private void showMenu() {
        System.out.println("\nMenu:");
        System.out.println("1. Add contact");
        System.out.println("2. Contact list");
        System.out.println("3. Search");
        System.out.println("4. Delete contact");
        System.out.println("5. Archive contact");
        System.out.println("6. Restore contact");
        System.out.println("7. Undo");
        System.out.println("8. Redo");
        System.out.println("u. Edit contact");
        System.out.println("f. Filter contacts");
        System.out.println("s. Sort contacts");
        System.out.println("b. Batch delete contacts");
        System.out.println("i. Import contacts from CSV");
        System.out.println("e. Export contacts to CSV");
        System.out.println("9. Exit");
        System.out.print("Select an action: ");
    }

    private void addContact() {
        System.out.print("Name: ");
        String firstName = scanner.nextLine();
        System.out.print("Last name: ");
        String lastName = scanner.nextLine();

        System.out.print("Telephones (separated by commas): ");
        String phonesRaw = scanner.nextLine();
        List<PhoneNumber> phones = Arrays.stream(phonesRaw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(PhoneNumber::new)
                .collect(Collectors.toList());

        System.out.print("Emails (separated by commas): ");
        String emailsRaw = scanner.nextLine();
        List<Email> emails = Arrays.stream(emailsRaw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(Email::new)
                .collect(Collectors.toList());

        System.out.print("Address (street, city, region, postal code, country): ");
        String addrRaw = scanner.nextLine();
        Address address = null;
        if (!addrRaw.isBlank()) {
            String[] parts = addrRaw.split(",");
            address = new Address(
                    parts.length > 0 ? parts[0].trim() : null,
                    parts.length > 1 ? parts[1].trim() : null,
                    parts.length > 2 ? parts[2].trim() : null,
                    parts.length > 3 ? parts[3].trim() : null,
                    parts.length > 4 ? parts[4].trim() : null
            );
        }

        Contact contact = ContactFactory.create(firstName, lastName, phones, emails, address);
        controller.createContact(contact);
        System.out.println("Contact created: " + contact.getId());
    }

    private void printContacts(List<Contact> contacts) {
        if (contacts.isEmpty()) {
            System.out.println("No contacts found.");
            return;
        }
        contacts.forEach(contact -> System.out.println(
                contact.getId() + " | " + contact.getFirstName() + " " + contact.getLastName()
                        + " | " + contact.getStatus()
                        + " | phones=" + contact.getPhones()
                        + " | emails=" + contact.getEmails()
        ));
    }

    private void listContacts() {
        printContacts(controller.listContacts());
    }

    private void searchContacts() {
        System.out.print("Search query: ");
        String query = scanner.nextLine();
        printContacts(controller.search(query));
    }

    private void deleteContact() {
        UUID id = promptForUuid("Enter contact ID to delete: ");
        if (id == null) return;
        Optional<Contact> contact = controller.getContact(id);
        if (contact.isPresent()) {
            controller.deleteContact(contact.get());
            System.out.println("Contact deleted (ID: " + id + ")");
        } else {
            System.out.println("No contact found with this ID");
        }
    }

    private void archiveContact() {
        UUID id = promptForUuid("Contact ID for archiving: ");
        if (id == null) return;
        Optional<Contact> contact = controller.getContact(id);
        if (contact.isPresent()) {
            controller.archiveContact(contact.get());
            System.out.println("Contact archived");
        } else {
            System.out.println("Contact not found");
        }
    }

    private void restoreContact() {
        UUID id = promptForUuid("Contact ID for recovery: ");
        if (id == null) return;
        Optional<Contact> contact = controller.getContact(id);
        if (contact.isPresent()) {
            controller.restoreContact(contact.get());
            System.out.println("Contact restored");
        } else {
            System.out.println("Contact not found");
        }
    }

    private void editContact() {
        UUID id = promptForUuid("Enter contact ID to edit: ");
        if (id == null) return;
        Optional<Contact> found = controller.getContact(id);
        if (found.isEmpty()) {
            System.out.println("Contact not found");
            return;
        }
        Contact contact = found.get();
        if (contact.getStatus() == ContactStatus.ARCHIVED) {
            System.out.println("Contact is archived and cannot be edited.");
            return;
        }

        System.out.print("First name [" + contact.getFirstName() + "] (blank to keep): ");
        String firstName = scanner.nextLine();
        System.out.print("Last name [" + contact.getLastName() + "] (blank to keep): ");
        String lastName = scanner.nextLine();
        if (!firstName.isBlank() || !lastName.isBlank()) {
            contact.updateNames(
                    firstName.isBlank() ? contact.getFirstName() : firstName,
                    lastName.isBlank() ? contact.getLastName() : lastName);
        }

        System.out.print("Phones (comma-separated, blank to keep): ");
        String phonesRaw = scanner.nextLine();
        if (!phonesRaw.isBlank()) {
            List<PhoneNumber> newPhones = Arrays.stream(phonesRaw.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty())
                    .map(PhoneNumber::new).collect(Collectors.toList());
            replacePhones(contact, newPhones);
        }

        System.out.print("Emails (comma-separated, blank to keep): ");
        String emailsRaw = scanner.nextLine();
        if (!emailsRaw.isBlank()) {
            List<Email> newEmails = Arrays.stream(emailsRaw.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty())
                    .map(Email::new).collect(Collectors.toList());
            replaceEmails(contact, newEmails);
        }

        System.out.print("Address (street, city, region, postal code, country; blank to keep, 'clear' to remove): ");
        String addrRaw = scanner.nextLine();
        if (!addrRaw.isBlank()) {
            if (addrRaw.trim().equalsIgnoreCase("clear") || addrRaw.trim().equals("-")) {
                contact.setAddress(null);
            } else {
                String[] parts = addrRaw.split(",");
                contact.setAddress(new Address(
                        parts.length > 0 ? parts[0].trim() : null,
                        parts.length > 1 ? parts[1].trim() : null,
                        parts.length > 2 ? parts[2].trim() : null,
                        parts.length > 3 ? parts[3].trim() : null,
                        parts.length > 4 ? parts[4].trim() : null
                ));
            }
        }

        controller.updateContact(contact);
        System.out.println("Contact updated: " + contact.getId());
    }

    // Adds new values first so the contact always retains at least one contact
    // point, then removes values absent from the new list.
    private void replacePhones(Contact contact, List<PhoneNumber> newPhones) {
        if (newPhones.isEmpty()) return;
        List<PhoneNumber> oldPhones = contact.getPhones();
        newPhones.forEach(contact::addPhone);
        oldPhones.stream().filter(p -> !newPhones.contains(p)).forEach(contact::removePhone);
    }

    private void replaceEmails(Contact contact, List<Email> newEmails) {
        if (newEmails.isEmpty()) return;
        List<Email> oldEmails = contact.getEmails();
        newEmails.forEach(contact::addEmail);
        oldEmails.stream().filter(e -> !newEmails.contains(e)).forEach(contact::removeEmail);
    }

    private void filterContacts() {
        System.out.println("1. Filter by status");
        System.out.println("2. Filter by created date range");
        System.out.print("Select filter type: ");
        String choice = scanner.nextLine().trim();
        switch (choice) {
            case "1" -> {
                System.out.print("Status (ACTIVE or ARCHIVED): ");
                String raw = scanner.nextLine().trim();
                ContactStatus status = ContactStatus.valueOf(raw.toUpperCase());
                printContacts(controller.filterByStatus(status));
            }
            case "2" -> {
                System.out.print("Created from (YYYY-MM-DD, blank for no lower bound): ");
                String fromRaw = scanner.nextLine().trim();
                System.out.print("Created to (YYYY-MM-DD, blank for no upper bound): ");
                String toRaw = scanner.nextLine().trim();
                LocalDate from;
                LocalDate to;
                try {
                    from = fromRaw.isEmpty() ? null : LocalDate.parse(fromRaw);
                    to = toRaw.isEmpty() ? null : LocalDate.parse(toRaw);
                } catch (DateTimeParseException e) {
                    System.out.println("Error: Invalid date format (expected YYYY-MM-DD): " + e.getMessage());
                    return;
                }
                printContacts(controller.filterByCreatedDate(from, to));
            }
            default -> System.out.println("Error: Invalid filter option: " + choice);
        }
    }

    private void sortContacts() {
        System.out.println("1. By last name");
        System.out.println("2. By first name");
        System.out.println("3. By created date");
        System.out.print("Select sorting criteria: ");
        String choice = scanner.nextLine().trim();
        Comparator<Contact> comparator = switch (choice) {
            case "1" -> Comparator.comparing(Contact::getLastName);
            case "2" -> Comparator.comparing(Contact::getFirstName);
            case "3" -> Comparator.comparing(Contact::getCreatedAt);
            default -> null;
        };
        if (comparator == null) {
            System.out.println("Error: Invalid sort option: " + choice);
            return;
        }
        printContacts(controller.sort(comparator));
    }

    private void batchDeleteContacts() {
        System.out.print("Enter contact IDs to delete (comma-separated, blank to cancel): ");
        String raw = scanner.nextLine().trim();
        if (raw.isEmpty()) {
            System.out.println("Batch delete cancelled.");
            return;
        }
        List<UUID> ids = Arrays.stream(raw.split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .map(UUID::fromString).collect(Collectors.toList());
        List<UUID> deleted = controller.deleteContacts(ids);
        System.out.println("Deleted " + deleted.size() + " contact(s).");
    }

    /**
     * Prompts for a UUID, re-prompting on invalid input until either a valid
     * UUID is entered or input is exhausted. Returns {@code null} if the user
     * provides no further input.
     */
    private UUID promptForUuid(String prompt) {
        while (true) {
            System.out.print(prompt);
            if (!scanner.hasNextLine()) return null;
            String raw = scanner.nextLine().trim();
            if (raw.isEmpty()) return null;
            try {
                return UUID.fromString(raw);
            } catch (IllegalArgumentException e) {
                System.out.println("Invalid UUID format — please try again.");
            }
        }
    }

    private void importContacts() {
        System.out.print("CSV file path to import: ");
        if (!scanner.hasNextLine()) return;
        String raw = scanner.nextLine().trim();
        if (raw.isEmpty()) {
            System.out.println("Import cancelled.");
            return;
        }
        try {
            ImportReport report = controller.importContacts(Path.of(raw));
            System.out.println("Import complete: " + report.summary());
            if (!report.getSkippedRows().isEmpty()) {
                System.out.println("Skipped rows:");
                report.getSkippedRows().forEach(rs ->
                        System.out.println("  row " + rs.rowNumber() + ": " + rs.reason()));
            }
        } catch (ImportException e) {
            System.out.println("Import failed: " + e.getMessage());
        }
    }

    private void exportContacts() {
        try {
            int written = controller.exportContacts(Path.of("contacts_export.csv"));
            System.out.println("Exported " + written + " contact(s) to contacts_export.csv");
        } catch (ExportException e) {
            System.out.println("Export refused: " + e.getMessage());
        }
    }

    private void undo() {
        if (controller.canUndo()) {
            controller.undo();
            System.out.println("Undo completed");
        } else {
            System.out.println("No commands for undo");
        }
        System.out.println("Undo stack size: " + controller.getUndoStackSize());
        System.out.println("Redo stack size: " + controller.getRedoStackSize());
    }

    private void redo() {
        if (controller.canRedo()) {
            controller.redo();
            System.out.println("Redo completed");
        } else {
            System.out.println("No commands for redo");
        }
        System.out.println("Undo stack size: " + controller.getUndoStackSize());
        System.out.println("Redo stack size: " + controller.getRedoStackSize());
    }
}
