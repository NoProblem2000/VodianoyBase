package com.vodianoy.pgvc.vcs;

import com.vodianoy.pgvc.storage.CommitNode;

import java.util.List;

/**
 * What a hard reset (rollback of the database) to {@code targetHash} would execute. The target may be an ancestor of
 * HEAD or a commit of another line of the same environment's local history.
 *
 * @param commitsToRevert commits of the current branch after the common ancestor, newest first (their down_sql runs
 *                        in this order)
 * @param rollbackSql     the combined down_sql (current line) and up_sql (target line), ready to be edited and
 *                        passed as customRollbackSql
 * @param commitsToApply  commits of the target line after the common ancestor, oldest first (their up_sql runs after
 *                        the reverts; empty for an ancestor target)
 */
public record RollbackPlan(String head, String targetHash, List<CommitNode> commitsToRevert, String rollbackSql,
                           List<CommitNode> commitsToApply) {
}
