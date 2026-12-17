package com.vodianoy.pgvc.vcs;

import com.vodianoy.pgvc.storage.CommitNode;

import java.util.List;

/** Outcome of a soft reset: HEAD moved from {@code previousHead} to {@code newHead}, the live schema was not touched. */
public record SoftResetResult(String previousHead, String newHead, List<CommitNode> commitsToLeave,
                              List<CommitNode> commitsToEnter) {
}
