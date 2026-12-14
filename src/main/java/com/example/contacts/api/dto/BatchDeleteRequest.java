package com.example.contacts.api.dto;

import java.util.List;
import java.util.UUID;

/** Batch-delete request payload: {@code {"ids": ["<uuid>", ...]}}. */
public record BatchDeleteRequest(List<UUID> ids) { }
