package com.vodianoy.pgvc.vcs;

import com.vodianoy.pgvc.storage.CommitNode;

import java.util.List;

/**
 * What a soft reset would do.
 *
 * @param commitsToLeave commits that stop being reachable from HEAD, newest first; they stay in the commit table and
 *                       in the graph as an abandoned line
 * @param commitsToEnter commits that become reachable from the new HEAD, newest first (non-empty when the target
 *                       belongs to another line of the local graph)
 */
public record SoftResetPlan(String head, CommitNode target, List<CommitNode> commitsToLeave,
                            List<CommitNode> commitsToEnter) {
}
