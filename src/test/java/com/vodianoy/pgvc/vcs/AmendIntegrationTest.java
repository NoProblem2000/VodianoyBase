package com.vodianoy.pgvc.vcs;

import com.vodianoy.pgvc.common.ApiException;
import com.vodianoy.pgvc.diff.ChangeItem;
import com.vodianoy.pgvc.diff.SchemaDiffResult;
import com.vodianoy.pgvc.model.schema.DatabaseSnapshot;
import com.vodianoy.pgvc.storage.AuditLogEntry;
import com.vodianoy.pgvc.storage.CommitNode;
import com.vodianoy.pgvc.support.TestDatabases;
import com.vodianoy.pgvc.support.TestDatabases.Services;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;

import static com.vodianoy.pgvc.support.TestDatabases.envId;
import static com.vodianoy.pgvc.support.TestDatabases.recreate;
import static com.vodianoy.pgvc.support.TestDatabases.sql;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** git commit --amend: adding working-tree changes to HEAD on real PostgreSQL databases. */
@EnabledIfEnvironmentVariable(named = "PGVC_TEST_JDBC_URL", matches = ".+")
class AmendIntegrationTest {

    private static final String DEV_DB = "pgvc_amend_dev";
    private static final String PROD_DB = "pgvc_amend_prod";

    @TempDir
    Path dir;

    private Services s;
    private final String dev = envId(DEV_DB);
    private final String prod = envId(PROD_DB);

    @BeforeEach
    void setUp() throws Exception {
        recreate(DEV_DB);
        recreate(PROD_DB);
        sql(DEV_DB, TestDatabases.fixture("rich-schema.sql"));
        s = new Services(dir, DEV_DB, PROD_DB);
        s.storage.initializeEnvironment(dev);
    }

    @AfterEach
    void tearDown() {
        s.close();
    }

    private CommitNode baseline() {
        return s.vc.commitWorkingTree(dev, new CommitRequest("Baseline", "alice", null, null, null)).commit();
    }

    private CommitNode execute(String message, String author, String description, String sql) {
        return s.vc.executeAndCommitSql(dev, new ExecuteMigrationRequest(message, author, sql, null, false,
                null, null, null, null, false, description)).commit();
    }

    @Test
    void amendAddsWorkingTreeChangesToHeadWithoutChangingOtherEnvironments() throws Exception {
        CommitNode base = baseline();
        CommitNode oldHead = execute("Add notes table", "bob", "Original description",
                "CREATE TABLE sales.notes (id int PRIMARY KEY);");
        s.vc.pushCommitsToEnvironment(dev, prod, null);
        assertThat(s.storage.getHead(prod)).contains(oldHead.hash());

        sql(DEV_DB, "ALTER TABLE sales.notes ADD COLUMN body text; CREATE TABLE sales.tags (id int);");
        int total = s.vc.getWorkingTreeStatus(dev).diff().getChanges().size();
        assertThat(total).isGreaterThan(0);
        List<AuditLogEntry> currentAudit = s.storage.readAuditLog(dev);

        CommitResult result = s.vc.amendHead(dev, new AmendRequest("Add notes table with body", "Includes tags",
                oldHead.hash(), null, total));
        CommitNode amended = result.commit();

        assertThat(amended.hash()).isNotEqualTo(oldHead.hash());
        assertThat(amended.parentHash()).isEqualTo(oldHead.parentHash()).isEqualTo(base.hash());
        assertThat(amended.author()).isEqualTo("bob");
        assertThat(amended.message()).isEqualTo("Add notes table with body");
        assertThat(amended.description()).isEqualTo("Includes tags");
        assertThat(amended.createdAt()).isAfterOrEqualTo(oldHead.createdAt());
        assertThat(result.changes()).extracting(ChangeItem::getObjectName)
                .contains("sales.notes", "sales.tags");
        assertThat(result.remainingChanges()).isZero();

        assertThat(s.storage.getHead(dev)).contains(amended.hash());
        assertThat(s.storage.getHead(prod)).contains(oldHead.hash());
        assertThat(s.storage.findCommit(dev, oldHead.hash())).isPresent();
        assertThat(s.storage.getCommitGraph(dev).commits()).extracting(CommitNode::hash)
                .contains(amended.hash(), oldHead.hash(), base.hash());
        assertThat(s.vc.getWorkingTreeStatus(dev).diff().isHasChanges()).isFalse();
        assertThat(s.storage.readAuditLog(dev)).isEmpty();

        DatabaseSnapshot snapshot = s.vc.getCommit(dev, amended.hash()).schemaSnapshot();
        assertThat(snapshot.getTables().get("sales.notes").getColumns()).containsKeys("id", "body");
        assertThat(snapshot.getTables()).containsKey("sales.tags");

        var history = s.vc.getCommit(dev, amended.hash()).ddlLogHistory();
        int oldHistory = s.vc.getCommit(dev, oldHead.hash()).ddlLogHistory() == null
                ? 0 : s.vc.getCommit(dev, oldHead.hash()).ddlLogHistory().size();
        assertThat(history.size()).isGreaterThanOrEqualTo(oldHistory + currentAudit.size());
    }

    @Test
    void amendCanAddOnlyTheSelectedWorkingTreeChanges() throws Exception {
        baseline();
        CommitNode oldHead = execute("Add head table", "alice", "Head description",
                "CREATE TABLE sales.head_table (id int);");
        sql(DEV_DB, "CREATE TABLE sales.amend_keep (id int); CREATE TABLE sales.amend_defer (id int);");
        SchemaDiffResult working = s.vc.getWorkingTreeStatus(dev).diff();
        List<Integer> selected = new java.util.ArrayList<>();
        for (int i = 0; i < working.getChanges().size(); i++) {
            if (working.getChanges().get(i).getObjectName().equals("sales.amend_keep")) selected.add(i);
        }
        assertThat(selected).hasSize(1);

        CommitResult result = s.vc.amendHead(dev, new AmendRequest(null, null, oldHead.hash(), selected,
                working.getChanges().size()));
        CommitNode amended = result.commit();

        assertThat(amended.message()).isEqualTo("Add head table");
        assertThat(amended.description()).isEqualTo("Head description");
        assertThat(amended.parentHash()).isEqualTo(oldHead.parentHash());
        assertThat(result.remainingChanges()).isEqualTo(1);
        DatabaseSnapshot snapshot = s.vc.getCommit(dev, amended.hash()).schemaSnapshot();
        assertThat(snapshot.getTables()).containsKeys("sales.head_table", "sales.amend_keep")
                .doesNotContainKey("sales.amend_defer");
        assertThat(s.vc.getWorkingTreeStatus(dev).diff().getChanges()).extracting(ChangeItem::getObjectName)
                .containsExactly("sales.amend_defer");
        assertThat(s.storage.getHead(dev)).contains(amended.hash());
        assertThat(s.storage.findCommit(dev, oldHead.hash())).isPresent();
        assertThat(s.storage.readAuditLog(dev)).isNotEmpty();
    }

    @Test
    void amendReportsNoWorkingTreeChangesAndMovedHead() throws Exception {
        CommitNode base = baseline();
        assertThatThrownBy(() -> s.vc.amendHead(dev, new AmendRequest(null, null, base.hash(), null, 0)))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getMessage()).contains("no uncommitted changes"));

        sql(DEV_DB, "CREATE TABLE sales.amend_pending (id int);");
        assertThatThrownBy(() -> s.vc.amendHead(dev, new AmendRequest(null, null, "stale-head", null, 1)))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getMessage()).contains("HEAD"));
        assertThat(s.storage.getHead(dev)).contains(base.hash());
        assertThat(s.vc.getWorkingTreeStatus(dev).diff().isHasChanges()).isTrue();
    }

    @Test
    void amendOfARootCommitKeepsItsNullParent() throws Exception {
        CommitNode root = baseline();
        sql(DEV_DB, "CREATE TABLE sales.root_amend (id int);");
        OffsetDateTime before = root.createdAt();
        CommitResult result = s.vc.amendHead(dev, new AmendRequest("Amended root", null, root.hash(), null, null));

        assertThat(result.commit().parentHash()).isNull();
        assertThat(result.commit().message()).isEqualTo("Amended root");
        assertThat(result.commit().createdAt()).isAfterOrEqualTo(before);
        assertThat(s.storage.getHead(dev)).contains(result.commit().hash());
        assertThat(s.storage.findCommit(dev, root.hash())).isPresent();
        assertThat(s.vc.getCommitChanges(dev, result.commit().hash()).getChanges())
                .extracting(ChangeItem::getObjectName).contains("sales.root_amend");
    }
}
