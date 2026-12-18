package com.vodianoy.pgvc.vcs;

import com.vodianoy.pgvc.storage.CommitNode;

import java.util.List;

/**
 * @param commit         the same commit with its new message/description (its hash does not change)
 * @param environmentIds environments whose copy of the commit was updated
 */
public record RenameCommitResult(CommitNode commit, List<String> environmentIds) {
}
