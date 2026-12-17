package com.vodianoy.pgvc.vcs;

/**
 * Soft reset of the branch (HEAD) of one environment: moves HEAD to {@code targetHash} without executing SQL or
 * changing the live schema. The difference between the target snapshot and the live schema then appears as
 * uncommitted changes.
 *
 * @param targetHash   commit to move HEAD to; it must exist in the environment's local commit table (an earlier
 *                     commit of the current history or a commit of an abandoned line)
 * @param expectedHead HEAD the UI was looking at; when set and HEAD moved since, the reset is refused
 */
public record SoftResetRequest(String targetHash, String expectedHead) {
}
