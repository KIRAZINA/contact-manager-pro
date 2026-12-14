package com.example.contacts.api.dto;

/** Snapshot of the session command (undo/redo) stacks. */
public record CommandStackStatus(boolean canUndo, boolean canRedo, int undoStackSize, int redoStackSize) { }
