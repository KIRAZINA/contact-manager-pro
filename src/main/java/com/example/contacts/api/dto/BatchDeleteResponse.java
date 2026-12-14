package com.example.contacts.api.dto;

import java.util.List;
import java.util.UUID;

/** Batch-delete result: ids actually deleted plus their count. */
public record BatchDeleteResponse(List<UUID> ids, int count) { }
