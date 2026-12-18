package com.vodianoy.pgvc.vcs;

import java.util.List;

/**
 * Adds the current working-tree changes to the HEAD commit (git commit --amend).
 *
 * @param message              new one-line summary; null or blank keeps the HEAD message
 * @param description          new optional description; null keeps the HEAD description, blank clears it
 * @param expectedHead         HEAD the UI was looking at; when it has moved since, the amend is rejected
 * @param changeIndexes        positions in the working-tree change list to add; null / empty = all changes
 * @param expectedTotalChanges number of working-tree changes the UI was looking at
 */
public record AmendRequest(String message, String description, String expectedHead, List<Integer> changeIndexes,
                           Integer expectedTotalChanges) {
}
