package com.vodianoy.pgvc.vcs;

import java.util.List;

/**
 * Commit of the working tree (Mode A).
 *
 * @param upSql        UP SQL as shown (and possibly edited) in the UI; blank = use the generated one
 * @param downSql      DOWN SQL as shown (and possibly edited) in the UI; blank = use the generated one
 * @param expectedHead HEAD the UI was looking at; when set and HEAD has moved since, the commit is rejected
 * @param description  optional longer description under the one-line {@code message}
 * @param changeIndexes positions in the working-tree change list to commit; null / empty = all changes. For a partial
 *                      commit the UP / DOWN SQL is generated from the selected changes (the edited scripts are not used)
 * @param expectedTotalChanges number of changes the UI was looking at; when set and the list changed since, the commit
 *                             is rejected (protects a partial selection from pointing at other changes)
 */
public record CommitRequest(String message, String author, String upSql, String downSql, String expectedHead,
                            String description, List<Integer> changeIndexes, Integer expectedTotalChanges) {
    public CommitRequest(String message, String author, String upSql, String downSql, String expectedHead) {
        this(message, author, upSql, downSql, expectedHead, null, null, null);
    }

    public CommitRequest(String message, String author, String upSql, String downSql, String expectedHead,
                         String description) {
        this(message, author, upSql, downSql, expectedHead, description, null, null);
    }
}
