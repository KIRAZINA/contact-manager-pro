package com.example.contacts.command;

public sealed interface Command
        permits CreateContactCommand, UpdateContactCommand, DeleteContactCommand,
                ArchiveContactCommand, RestoreContactCommand, BulkImportContactsCommand,
                BulkDeleteContactsCommand {

    void execute();

    void undo();

    String description();
}
