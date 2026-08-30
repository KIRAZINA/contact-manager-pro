package com.example.contacts.repository;

import com.example.contacts.domain.entity.Contact;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ContactRepository {

    Optional<Contact> findById(UUID id);

    List<Contact> findAll();

    // Full-text search (name, email, phone number)
    List<Contact> fullTextSearch(String query);

    // Filters
    List<Contact> filterByStatus(com.example.contacts.domain.enum_.ContactStatus status);

    List<Contact> filterByCreatedDateRange(LocalDate fromInclusive, LocalDate toInclusive);

    // CRUD
    Contact save(Contact contact); // create or update by id

    boolean deleteById(UUID id);

    // Batch operations
    List<UUID> deleteAllById(List<UUID> ids);

    /**
     * Persists a batch of contacts atomically. Either every contact in the
     * batch is saved, or none of them is. Returns the input list unchanged
     * for caller convenience.
     */
    List<Contact> saveAll(List<Contact> contacts);

    void flush();
}
