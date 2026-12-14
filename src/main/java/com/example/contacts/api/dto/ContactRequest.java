package com.example.contacts.api.dto;

import java.util.List;

/**
 * Create/replace request payload. {@code status} is accepted for symmetry
 * with the response but ignored on writes: lifecycle transitions go through
 * the dedicated archive/restore endpoints.
 */
public record ContactRequest(String firstName,
                             String lastName,
                             List<String> phones,
                             List<String> emails,
                             AddressDto address,
                             String status) { }
