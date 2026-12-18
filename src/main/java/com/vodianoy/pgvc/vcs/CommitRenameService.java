package com.vodianoy.pgvc.vcs;

import com.vodianoy.pgvc.common.ApiException;
import com.vodianoy.pgvc.environment.Environment;
import com.vodianoy.pgvc.environment.EnvironmentManagerService;
import com.vodianoy.pgvc.storage.CommitNode;
import com.vodianoy.pgvc.storage.CommitRecord;
import com.vodianoy.pgvc.storage.PgVcStatus;
import com.vodianoy.pgvc.storage.PgVcStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Edits the message and description of a commit in every environment that has it.
 *
 * <p>The commit hash is its stable identity: parent links, refs, offline bundles and exports refer to it, so renaming
 * keeps the hash unchanged and does not rewrite descendants. To avoid two different messages for the same hash, all
 * configured environments must be reachable and every copy of the commit is updated. An unreachable environment makes
 * the rename unavailable, just like deleting commits.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommitRenameService {

    private final EnvironmentManagerService environments;
    private final PgVcStorageService storage;

    public RenameCommitResult rename(String hash, RenameCommitRequest request) {
        String message = requireMessage(request == null ? null : request.message());
        String description = normalizeDescription(request == null ? null : request.description());
        if (hash == null || hash.isBlank()) {
            throw ApiException.notFound("commit.renameNotFound", hash);
        }
        String commitHash = hash.strip();

        List<String> unreachable = new ArrayList<>();
        List<String> targets = new ArrayList<>();
        CommitRecord first = null;
        for (Environment environment : environments.listEnvironments()) {
            String envId = environment.getId();
            PgVcStatus status;
            try {
                status = storage.getStatus(envId);
            } catch (RuntimeException e) {
                unreachable.add(environment.getName());
                continue;
            }
            if (!status.reachable()) {
                unreachable.add(environment.getName());
                continue;
            }
            if (!status.initialized()) {
                continue;
            }
            try {
                Optional<CommitRecord> found = storage.findCommit(envId, commitHash);
                if (found.isPresent()) {
                    targets.add(envId);
                    if (first == null) {
                        first = found.get();
                    }
                }
            } catch (RuntimeException e) {
                unreachable.add(environment.getName());
            }
        }
        if (!unreachable.isEmpty()) {
            throw ApiException.conflict("commit.renameOffline", String.join(", ", unreachable));
        }
        if (first == null) {
            throw ApiException.notFound("commit.renameNotFound", commitHash);
        }

        for (String envId : targets) {
            environments.getTransactionTemplate(envId).executeWithoutResult(tx -> {
                storage.lockHistory(envId);
                if (storage.updateCommitMessage(envId, commitHash, message, description) == 0) {
                    throw ApiException.notFound("commit.renameNotFound", commitHash);
                }
            });
        }
        CommitNode updated = new CommitNode(first.getHash(), first.getParentHash(), first.getAuthor(), message,
                description, first.getCreatedAt());
        log.info("Renamed commit {} in {} environment(s): \"{}\"", shortHash(commitHash), targets.size(), message);
        return new RenameCommitResult(updated, targets);
    }

    private static String requireMessage(String message) {
        if (message == null || message.isBlank()) {
            throw ApiException.badRequest("commit.messageRequired");
        }
        return message.strip();
    }

    private static String normalizeDescription(String description) {
        return description == null || description.isBlank() ? null : description.strip();
    }

    private static String shortHash(String hash) {
        return hash == null ? "null" : hash.substring(0, Math.min(8, hash.length()));
    }
}
