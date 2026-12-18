package com.vodianoy.pgvc.vcs;

import com.vodianoy.pgvc.diff.SchemaDiffResult;
import com.vodianoy.pgvc.introspection.PostgresSchemaIntrospector;
import com.vodianoy.pgvc.model.schema.DatabaseSnapshot;
import com.vodianoy.pgvc.storage.AuditLogEntry;
import com.vodianoy.pgvc.storage.CommitGraph;
import com.vodianoy.pgvc.storage.PgVcStatus;
import com.vodianoy.pgvc.storage.PgVcStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Version control REST API:
 * <ul>
 *   <li>{@code /api/environments/{envId}/pgvc/*} - _pgvc initialization, status, commit graph, HEAD, DDL audit log;</li>
 *   <li>{@code /api/environments/{envId}/schema/*} - live schema read from pg_catalog;</li>
 *   <li>{@code /api/environments/{envId}/vc/*} - working tree, commits (Mode A / Mode B), rollback;</li>
 *   <li>{@code /api/vc/*} - all environments: merged graph, comparison, push, link (baseline).</li>
 * </ul>
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class VcController {

    private final PgVcStorageService storage;
    private final PostgresSchemaIntrospector introspector;
    private final VersionControlService versionControl;
    private final CommitDeletionService deletion;
    private final CommitRenameService rename;

    // ------------------------------------------------------------------ _pgvc metadata

    @PostMapping("/environments/{envId}/pgvc/initialize")
    public PgVcStatus initialize(@PathVariable String envId) {
        return storage.initializeEnvironment(envId);
    }

    @GetMapping("/environments/{envId}/pgvc/status")
    public PgVcStatus status(@PathVariable String envId) {
        return storage.getStatus(envId);
    }

    @GetMapping("/environments/{envId}/pgvc/commits")
    public CommitGraph commits(@PathVariable String envId) {
        return storage.getCommitGraph(envId);
    }

    @GetMapping("/environments/{envId}/pgvc/head")
    public Map<String, String> head(@PathVariable String envId) {
        // singletonMap allows a null value (empty history)
        return Collections.singletonMap("head", storage.getHead(envId).orElse(null));
    }

    @GetMapping("/environments/{envId}/pgvc/audit-log")
    public List<AuditLogEntry> auditLog(@PathVariable String envId) {
        return storage.readAuditLog(envId);
    }

    /** Clears the audit log completely, or up to and including {@code upToId}. */
    @DeleteMapping("/environments/{envId}/pgvc/audit-log")
    public Map<String, Integer> clearAuditLog(@PathVariable String envId, @RequestParam(required = false) Long upToId) {
        int deleted = upToId == null ? storage.clearAuditLog(envId) : storage.clearAuditLog(envId, upToId);
        return Map.of("deleted", deleted);
    }

    // ------------------------------------------------------------------ live schema

    @GetMapping("/environments/{envId}/schema/schemas")
    public List<String> schemas(@PathVariable String envId) {
        return introspector.listSchemas(envId);
    }

    /** Snapshot of the live schema; {@code ?schemas=sales,billing} restricts it to some schemas. */
    @GetMapping("/environments/{envId}/schema/snapshot")
    public DatabaseSnapshot snapshot(@PathVariable String envId,
                                     @RequestParam(name = "schemas", required = false) List<String> schemas) {
        return introspector.introspect(envId, schemas);
    }

    // ------------------------------------------------------------------ working tree, commits, rollback

    /**
     * Uncommitted changes. With {@code includeSnapshot=true} the response also carries the live snapshot the diff was
     * computed from, so the UI reads the catalog once per Refresh instead of twice (working tree + schema explorer).
     */
    @GetMapping("/environments/{envId}/vc/working-tree")
    public WorkingTreeStatus workingTree(@PathVariable String envId,
                                         @RequestParam(defaultValue = "false") boolean includeSnapshot) {
        return versionControl.getWorkingTreeStatus(envId, includeSnapshot);
    }

    /** Mode A: record the working tree as a commit. */
    /**
     * Runs a quick fix of the live schema (v1.9.1: a default that uses the sequence of another schema). Not committed:
     * the result shows up in the working tree.
     */
    @PostMapping("/environments/{envId}/vc/quick-fix")
    public QuickFixResult quickFix(@PathVariable String envId, @RequestBody QuickFixRequest request) {
        QuickFixRequest r = request == null ? new QuickFixRequest(envId, null, null, null, null)
                : new QuickFixRequest(envId, request.objectName(), request.kind(), request.lockTimeout(), request.statementTimeout());
        return versionControl.applyQuickFix(r);
    }

    @PostMapping("/environments/{envId}/vc/commit")
    public CommitResult commit(@PathVariable String envId, @RequestBody CommitRequest request) {
        return versionControl.commitWorkingTree(envId, request);
    }

    /** Mode A amend: add the working-tree changes (all or selected) to the HEAD commit (git commit --amend). */
    @PostMapping("/environments/{envId}/vc/amend")
    public CommitResult amend(@PathVariable String envId, @RequestBody AmendRequest request) {
        return versionControl.amendHead(envId, request);
    }

    /**
     * Mode B: execute a migration (one transaction, or one per {@code -- pgvc:step}) and commit it. With
     * {@code dryRun: true} the migration runs in a transaction that is rolled back and a {@link DryRunResult} is
     * returned instead of a {@link CommitResult}.
     */
    @PostMapping("/environments/{envId}/vc/execute")
    public Object execute(@PathVariable String envId, @RequestBody ExecuteMigrationRequest request) {
        return request.dryRun() ? versionControl.dryRun(envId, request) : versionControl.executeAndCommitSql(envId, request);
    }

    /** Migration Safety &amp; Lock Analyzer for arbitrary SQL against the live schema and table sizes. */
    @PostMapping("/environments/{envId}/vc/analyze")
    public com.vodianoy.pgvc.safety.SqlSafetyReport analyze(@PathVariable String envId, @RequestBody AnalyzeRequest request) {
        ExecuteMigrationRequest r = new ExecuteMigrationRequest("analyze", null,
                request.sql() == null || request.sql().isBlank() ? "-- empty" : request.sql(), null, false, null, null,
                request.preScript(), request.postScript(), false);
        return versionControl.analyzeSql(envId, VersionControlService.migrationScript(r));
    }

    /** SQL to analyze; pre / post scripts are analyzed with it. */
    public record AnalyzeRequest(String sql, String preScript, String postScript) {
    }

    @GetMapping("/environments/{envId}/vc/commits/{hash}")
    public CommitDetails commitDetails(@PathVariable String envId, @PathVariable String hash) {
        return versionControl.getCommit(envId, hash);
    }

    /** Schema changes introduced by a commit (parent snapshot vs commit snapshot). */
    @GetMapping("/environments/{envId}/vc/commits/{hash}/changes")
    public SchemaDiffResult commitChanges(@PathVariable String envId, @PathVariable String hash) {
        return versionControl.getCommitChanges(envId, hash);
    }

    @GetMapping("/environments/{envId}/vc/rollback-plan")
    public RollbackPlan rollbackPlan(@PathVariable String envId, @RequestParam("target") String targetHash) {
        return versionControl.getRollbackPlan(envId, targetHash);
    }

    @PostMapping("/environments/{envId}/vc/rollback")
    public RollbackResult rollback(@PathVariable String envId, @RequestBody RollbackRequest request) {
        return versionControl.rollbackToCommit(envId, request);
    }

    /** What moving the branch HEAD to a commit without changing the database would do (git reset --soft). */
    @GetMapping("/environments/{envId}/vc/soft-reset-plan")
    public SoftResetPlan softResetPlan(@PathVariable String envId, @RequestParam("target") String targetHash) {
        return versionControl.getSoftResetPlan(envId, targetHash);
    }

    /** Moves the branch HEAD to a commit, keeps the live schema and shows the difference as uncommitted changes. */
    @PostMapping("/environments/{envId}/vc/soft-reset")
    public SoftResetResult softReset(@PathVariable String envId, @RequestBody SoftResetRequest request) {
        return versionControl.softResetToCommit(envId, request);
    }

    // ------------------------------------------------------------------ all environments

    /** Commits of all environments in one graph with the HEAD badge of every environment. */
    @GetMapping("/vc/graph")
    public GlobalGraph graph() {
        return versionControl.getGlobalGraph();
    }

    @GetMapping("/vc/compare")
    public EnvironmentComparison compare(@RequestParam("source") String sourceEnvId,
                                         @RequestParam("target") String targetEnvId) {
        return versionControl.compareEnvironments(sourceEnvId, targetEnvId);
    }

    /** Online push of the missing commits from the source to the target environment. */
    @PostMapping("/vc/push")
    public PushResult push(@RequestBody PushRequest request) {
        return versionControl.pushCommitsToEnvironment(request);
    }

    /**
     * Baseline: links an environment whose schema already exists to the history of the source environment without
     * executing migrations (its live schema must match the chosen commit).
     */
    /** What deleting a commit (mode COMMIT) or its abandoned branch (mode BRANCH) would remove, and what blocks it. */
    @GetMapping("/vc/commits/{hash}/deletion-plan")
    public DeletionPlan deletionPlan(@PathVariable("hash") String hash,
                                     @RequestParam(value = "mode", defaultValue = "COMMIT") DeletionMode mode) {
        return deletion.plan(hash, mode);
    }

    /** Deletes a commit that no environment uses (with its descendants; BRANCH: with its abandoned branch). */
    @DeleteMapping("/vc/commits/{hash}")
    public DeletionResult deleteCommit(@PathVariable("hash") String hash,
                                       @RequestParam(value = "mode", defaultValue = "COMMIT") DeletionMode mode) {
        return deletion.delete(hash, mode);
    }

    /** Changes the message/description of a commit in every environment that has it; the hash stays the same. */
    @PutMapping("/vc/commits/{hash}")
    public RenameCommitResult renameCommit(@PathVariable("hash") String hash, @RequestBody RenameCommitRequest request) {
        return rename.rename(hash, request);
    }

    /** What reverting one commit (git revert) would execute on {@code envId}. */
    @GetMapping("/environments/{envId}/vc/revert-plan")
    public RevertPlan revertPlan(@PathVariable String envId, @RequestParam("target") String targetHash) {
        return versionControl.getRevertPlan(envId, targetHash);
    }

    /** Reverts one commit of the history with a new commit on top of HEAD. */
    @PostMapping("/vc/revert")
    public CommitResult revert(@RequestBody RevertRequest request) {
        return versionControl.revertCommit(request);
    }

    /** Differences that linking would leave as uncommitted changes of the target (UP = target -> commit). */
    @GetMapping("/vc/link-preview")
    public LinkPreview linkPreview(@RequestParam("source") String source, @RequestParam("target") String target,
                                   @RequestParam(value = "commit", required = false) String commit) {
        return versionControl.linkPreview(source, target, commit);
    }

    @PostMapping("/vc/link")
    public LinkResult link(@RequestBody LinkRequest request) {
        return versionControl.linkEnvironmentToHistory(request);
    }
}
