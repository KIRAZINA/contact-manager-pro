package com.example.contacts.api.dto;

import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;

import java.util.List;
import java.util.UUID;

/** Contact JSON representation, including its strong {@code etag}. */
public record ContactResponse(UUID id,
                              String firstName,
                              String lastName,
                              List<String> phones,
                              List<String> emails,
                              AddressDto address,
                              String status,
                              String createdAt,
                              String updatedAt,
                              String etag) {

    public static ContactResponse from(Contact contact) {
        return new ContactResponse(
                contact.getId(),
                contact.getFirstName(),
                contact.getLastName(),
                contact.getPhones().stream().map(PhoneNumber::normalized).toList(),
                contact.getEmails().stream().map(Email::normalized).toList(),
                contact.getAddress().map(AddressDto::fromDomain).orElse(null),
                contact.getStatus().name(),
                contact.getCreatedAt().toString(),
                contact.getUpdatedAt().toString(),
                ContactEtag.compute(contact));
    }
}
