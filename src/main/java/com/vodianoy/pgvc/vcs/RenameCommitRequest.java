package com.vodianoy.pgvc.vcs;

/**
 * New human-readable text of an existing commit.
 *
 * @param message     required one-line summary shown in the graph
 * @param description optional longer description; null or blank clears it
 */
public record RenameCommitRequest(String message, String description) {
}
