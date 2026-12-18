package com.vodianoy.pgvc.vcs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.vodianoy.pgvc.common.ApiException;
import com.vodianoy.pgvc.config.PgVcProperties;
import com.vodianoy.pgvc.diff.ChangeItem;
import com.vodianoy.pgvc.diff.ChangeType;
import com.vodianoy.pgvc.diff.ObjectType;
import com.vodianoy.pgvc.diff.SchemaDiffEngine;
import com.vodianoy.pgvc.diff.SchemaDiffResult;
import com.vodianoy.pgvc.environment.Environment;
import com.vodianoy.pgvc.environment.EnvironmentManagerService;
import com.vodianoy.pgvc.introspection.PostgresSchemaIntrospector;
import com.vodianoy.pgvc.model.schema.DatabaseSnapshot;
import com.vodianoy.pgvc.model.schema.FunctionModel;
import com.vodianoy.pgvc.model.schema.TableModel;
import com.vodianoy.pgvc.storage.CommitNode;
import com.vodianoy.pgvc.storage.PgVcStorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * End-to-end version control on a real PostgreSQL 11+ server (enabled when PGVC_TEST_JDBC_URL is set):
 * baseline commit, Mode A with renames and view dependencies, Mode B, UP scripts replayed on an empty database,
 * rollback with verification.
 */
@EnabledIfEnvironmentVariable(named = "PGVC_TEST_JDBC_URL", matches = ".+")
class VersionControlServiceIntegrationTest {

    private static final String BASE_URL = System.getenv("PGVC_TEST_JDBC_URL");
    private static final String USER = System.getenv().getOrDefault("PGVC_TEST_USER", "postgres");
    private static final String PASSWORD = System.getenv().getOrDefault("PGVC_TEST_PASSWORD", "");
    private static final String DEV = "pgvc_step3_dev";
    private static final String REPLICA = "pgvc_step3_replica";

    @TempDir
    Path dir;

    private EnvironmentManagerService environments;
    private PgVcStorageService storage;
    private PostgresSchemaIntrospector introspector;
    private VersionControlService vc;
    private final SchemaDiffEngine engine = new SchemaDiffEngine();

    private static String url(String db) {
        return BASE_URL.substring(0, BASE_URL.lastIndexOf('/') + 1) + db;
    }

    private static void sql(String db, String sql) throws SQLException {
        try (Connection c = DriverManager.getConnection(url(db), USER, PASSWORD); Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static int queryInt(String db, String sql) throws SQLException {
        try (Connection c = DriverManager.getConnection(url(db), USER, PASSWORD);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        String adminDb = BASE_URL.substring(BASE_URL.lastIndexOf('/') + 1);
        for (String db : List.of(DEV, REPLICA)) {
            sql(adminDb, "DROP DATABASE IF EXISTS " + db);
            sql(adminDb, "CREATE DATABASE " + db);
        }
        sql(DEV, new ClassPathResource("fixtures/rich-schema.sql").getContentAsString(StandardCharsets.UTF_8));

        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        PgVcProperties props = new PgVcProperties();
        props.setEnvironmentsFile(dir.resolve("pgvc-environments.json").toString());
        environments = new EnvironmentManagerService(props, mapper);
        environments.addEnvironment(Environment.builder().name("Dev").jdbcUrl(url(DEV)).username(USER).password(PASSWORD).build());
        environments.addEnvironment(Environment.builder().name("Replica").jdbcUrl(url(REPLICA)).username(USER).password(PASSWORD).build());
        storage = new PgVcStorageService(environments);
        introspector = new PostgresSchemaIntrospector(environments);
        org.springframework.context.MessageSource messages = new com.vodianoy.pgvc.config.I18nConfig().messageSource();
        vc = new VersionControlService(environments, storage, introspector, engine, mapper, new CommitHistory(storage),
                new com.vodianoy.pgvc.execution.MigrationRunner(environments, props, messages),
                new com.vodianoy.pgvc.safety.MigrationSafetyAnalyzer(messages));
        storage.initializeEnvironment("dev");
    }

    @AfterEach
    void tearDown() {
        environments.destroy();
    }

    private CommitNode baseline() {
        return vc.commitWorkingTree("dev", new CommitRequest("Baseline", "alice", null, null, null)).commit();
    }

    private static final String MODE_A_CHANGES = """
            ALTER TABLE sales.orders RENAME TO purchases;
            ALTER TABLE sales.purchases RENAME COLUMN note TO remark;
            DROP VIEW sales.v_big_orders; DROP VIEW sales.v_orders; DROP MATERIALIZED VIEW billing.mv_totals;
            ALTER TABLE sales.purchases ALTER COLUMN amount TYPE numeric(14,2);
            CREATE VIEW sales.v_orders AS
                SELECT o.id, o.amount, c.email FROM sales.purchases o JOIN sales.customers c ON c.id = o.customer_id;
            CREATE VIEW sales.v_big_orders AS SELECT * FROM sales.v_orders WHERE amount > 100;
            CREATE MATERIALIZED VIEW billing.mv_totals AS
                SELECT customer_id, sum(amount) AS total FROM sales.purchases GROUP BY customer_id;
            CREATE UNIQUE INDEX mv_totals_customer_idx ON billing.mv_totals (customer_id);
            ALTER TABLE sales.purchases ADD COLUMN channel text DEFAULT 'web';
            CREATE TABLE billing.events_2026_02 PARTITION OF billing.events FOR VALUES FROM ('2026-02-01') TO ('2026-03-01');
            ALTER SEQUENCE sales.invoice_no INCREMENT 10;
            """;

    @Test
    void workingTreeOfAnEmptyHistoryContainsTheWholeSchema() {
        WorkingTreeStatus status = vc.getWorkingTreeStatus("dev");

        assertThat(status.head()).isNull();
        assertThat(status.diff().isHasChanges()).isTrue();
        assertThat(status.diff().getChanges()).allMatch(c -> c.getChangeType() == ChangeType.ADDED);
        assertThat(status.diff().getChanges()).extracting(ChangeItem::getObjectName)
                .contains("sales", "sales.orders", "billing.events_2026_01", "sales.v_orders", "sales.invoice_no");
    }

    @Test
    void fullWorkflow() throws Exception {
        // ---- baseline
        CommitNode c1 = baseline();
        assertThat(storage.getHead("dev")).contains(c1.hash());
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();

        // ---- Mode A: changes from an external IDE, captured by the event triggers
        sql(DEV, MODE_A_CHANGES);
        WorkingTreeStatus wt = vc.getWorkingTreeStatus("dev");
        SchemaDiffResult diff = wt.diff();
        assertThat(wt.head()).isEqualTo(c1.hash());
        assertThat(wt.auditLog()).isNotEmpty();
        ChangeItem rename = diff.getChanges().stream()
                .filter(c -> c.getChangeType() == ChangeType.RENAMED && c.getObjectType() == ObjectType.TABLE)
                .findFirst().orElseThrow();
        assertThat(rename.getUpSql()).isEqualTo("ALTER TABLE sales.orders RENAME TO purchases;");
        assertThat(rename.getDownSql()).isEqualTo("ALTER TABLE sales.purchases RENAME TO orders;");
        assertThat(diff.getUpSql()).contains("ALTER TABLE sales.purchases RENAME COLUMN note TO remark;");
        String up = diff.getUpSql();
        assertThat(up.indexOf("DROP VIEW IF EXISTS sales.v_big_orders"))
                .isLessThan(up.indexOf("DROP VIEW IF EXISTS sales.v_orders"));
        assertThat(up.indexOf("DROP VIEW IF EXISTS sales.v_orders")).isLessThan(up.indexOf("TYPE numeric(14,2)"));
        assertThat(up.indexOf("TYPE numeric(14,2)")).isLessThan(up.indexOf("CREATE OR REPLACE VIEW sales.v_orders"));

        assertThatThrownBy(() -> vc.commitWorkingTree("dev", new CommitRequest("stale", "bob", null, null, "0000")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));

        String editedUp = "-- reviewed by alice\n" + diff.getUpSql();
        CommitResult r2 = vc.commitWorkingTree("dev", new CommitRequest("Rename orders, widen amount", "alice",
                editedUp, diff.getDownSql(), c1.hash()));
        CommitNode c2 = r2.commit();
        assertThat(c2.parentHash()).isEqualTo(c1.hash());
        assertThat(vc.getCommit("dev", c2.hash()).upSql()).isEqualTo(editedUp);
        assertThat(vc.getCommit("dev", c2.hash()).ddlLogHistory()).isNotNull();
        assertThat(storage.readAuditLog("dev")).isEmpty();
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();

        // ---- Mode B: execute & commit in one transaction
        CommitResult r3 = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Add audit table", "bob", """
                CREATE TABLE sales.audit (id bigserial PRIMARY KEY, at timestamptz NOT NULL DEFAULT now(), data jsonb);
                CREATE VIEW sales.v_audit AS SELECT id, at FROM sales.audit;
                """, null, false));
        CommitNode c3 = r3.commit();
        assertThat(r3.changes()).extracting(ChangeItem::getObjectName).contains("sales.audit", "sales.v_audit");
        assertThat(vc.getCommit("dev", c3.hash()).downSql()).contains("DROP TABLE sales.audit;")
                .contains("DROP VIEW IF EXISTS sales.v_audit;");
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();

        assertThatThrownBy(() -> vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("broken", "bob",
                "CREATE TABLE sales.half_done (id int); SELECT 1/0;", null, false)))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("tx", "bob",
                "BEGIN;\nCREATE TABLE sales.x (id int);\nCOMMIT;", null, false)))
                .isInstanceOf(ApiException.class);
        assertThat(storage.getHead("dev")).contains(c3.hash());
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).as("failed migration left nothing").isFalse();

        sql(DEV, "CREATE TABLE sales.uncommitted (id int)");
        assertThatThrownBy(() -> vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("dirty", "bob",
                "CREATE TABLE sales.y (id int);", null, false)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getMessage()).contains("uncommitted"));
        sql(DEV, "DROP TABLE sales.uncommitted; DELETE FROM _pgvc.ddl_audit_log;");

        // ---- the stored UP scripts rebuild the schema on an empty database
        for (CommitNode c : List.of(c1, c2, c3)) {
            sql(REPLICA, vc.getCommit("dev", c.hash()).upSql());
        }
        SchemaDiffResult replicaDiff = engine.diff(vc.getCommit("dev", c3.hash()).schemaSnapshot(),
                introspector.introspect("replica"));
        assertThat(replicaDiff.isHasChanges()).as("replayed UP scripts:\n" + replicaDiff.getUpSql()).isFalse();

        // ---- rollback
        RollbackPlan plan = vc.getRollbackPlan("dev", c1.hash());
        assertThat(plan.commitsToRevert()).extracting(CommitNode::hash).containsExactly(c3.hash(), c2.hash());
        assertThat(plan.commitsToApply()).isEmpty();
        assertThat(plan.noSqlRequired()).isFalse();
        assertThat(plan.rollbackSql()).contains("-- >>> revert").contains("DROP TABLE sales.audit;");

        assertThatThrownBy(() -> vc.rollbackToCommit("dev", c1.hash(), "SELECT 1;"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getMessage()).contains("still differs"));
        assertThat(storage.getHead("dev")).contains(c3.hash());

        sql(DEV, "CREATE TABLE sales.uncommitted (id int)");
        assertThatThrownBy(() -> vc.rollbackToCommit("dev", c1.hash(), null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getMessage()).contains("uncommitted"));
        sql(DEV, "DROP TABLE sales.uncommitted");

        RollbackResult rolledBack = vc.rollbackToCommit("dev", c1.hash(), null);
        assertThat(rolledBack.verified()).isTrue();
        assertThat(rolledBack.revertedCommits()).hasSize(2);
        assertThat(rolledBack.appliedCommits()).isEmpty();
        assertThat(storage.getHead("dev")).contains(c1.hash());
        assertThat(storage.readAuditLog("dev")).isEmpty();
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();
        assertThat(introspector.introspect("dev").getTables()).containsKey("sales.orders").doesNotContainKey("sales.purchases");

        // ---- history is kept; a new commit starts a branch from the restored commit
        assertThat(storage.getCommitGraph("dev").commits()).hasSize(3);
        CommitNode branch = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Branch", "carol",
                "ALTER TABLE sales.orders ADD COLUMN coupon text;", null, false)).commit();
        assertThat(branch.parentHash()).isEqualTo(c1.hash());
        RollbackPlan crossLine = vc.getRollbackPlan("dev", c3.hash());
        assertThat(crossLine.commitsToRevert()).extracting(CommitNode::hash).containsExactly(branch.hash());
        assertThat(crossLine.commitsToApply()).extracting(CommitNode::hash).containsExactly(c2.hash(), c3.hash());
    }

    @Test
    void cancellingCommitsRollBackByMovingHeadWithoutRunningSql() {
        CommitNode base = baseline();
        CommitNode add = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Add temp tables", "alice",
                "CREATE TABLE sales.temp_one (id int);\nCREATE TABLE sales.temp_two (id int);", null, false)).commit();
        CommitNode drop = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Drop temp tables", "alice",
                "DROP TABLE sales.temp_one;\nDROP TABLE sales.temp_two;", null, false)).commit();

        RollbackPlan plan = vc.getRollbackPlan("dev", base.hash());
        assertThat(plan.commitsToRevert()).extracting(CommitNode::hash).containsExactly(drop.hash(), add.hash());
        assertThat(plan.commitsToApply()).isEmpty();
        assertThat(plan.noSqlRequired()).isTrue();
        assertThat(plan.rollbackSql()).isEmpty();

        RollbackResult reset = vc.rollbackToCommit("dev", new RollbackRequest(base.hash(), null, false, false));
        assertThat(reset.verified()).isTrue();
        assertThat(reset.executedSql()).isEmpty();
        assertThat(reset.revertedCommits()).extracting(CommitNode::hash).containsExactly(drop.hash(), add.hash());
        assertThat(storage.getHead("dev")).contains(base.hash());
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();
        assertThat(storage.getCommitGraph("dev").commits()).extracting(CommitNode::hash)
                .contains(base.hash(), add.hash(), drop.hash());
    }

    @Test
    void cancellingWorkingTreeCommitsAlsoSkipGeneratedRollbackSql() throws Exception {
        CommitNode base = baseline();
        sql(DEV, "CREATE TABLE sales.temp_worktree (id int);");
        CommitNode add = vc.commitWorkingTree("dev", new CommitRequest("Add temp table", "alice", null, null, null))
                .commit();
        sql(DEV, "DROP TABLE sales.temp_worktree;");
        CommitNode drop = vc.commitWorkingTree("dev", new CommitRequest("Drop temp table", "alice", null, null, null))
                .commit();

        RollbackPlan plan = vc.getRollbackPlan("dev", base.hash());
        assertThat(plan.commitsToRevert()).extracting(CommitNode::hash).containsExactly(drop.hash(), add.hash());
        assertThat(plan.noSqlRequired()).isTrue();
        assertThat(plan.rollbackSql()).isEmpty();
    }

    @Test
    void cancellingSchemaStillRunsACustomDataChangingDownScript() throws Exception {
        CommitNode base = baseline();
        vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Add keeper", "alice",
                "CREATE TABLE sales.keeper (id int PRIMARY KEY, val int);\nINSERT INTO sales.keeper VALUES (1, 10);",
                "DROP TABLE sales.keeper;", false));
        CommitNode target = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Add temporary column", "alice",
                "ALTER TABLE sales.keeper ADD COLUMN tmp int;", null, false)).commit();
        vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Drop temporary column", "alice",
                "ALTER TABLE sales.keeper DROP COLUMN tmp;",
                "ALTER TABLE sales.keeper ADD COLUMN tmp int;\nUPDATE sales.keeper SET val = val + 1;", false));

        RollbackPlan plan = vc.getRollbackPlan("dev", target.hash());
        assertThat(plan.noSqlRequired()).as("custom data-changing DOWN SQL must not be skipped").isFalse();
        assertThat(plan.rollbackSql()).contains("UPDATE sales.keeper SET val = val + 1");

        RollbackResult reset = vc.rollbackToCommit("dev", new RollbackRequest(target.hash(), null, false, false));
        assertThat(reset.verified()).isTrue();
        assertThat(reset.executedSql()).contains("UPDATE sales.keeper SET val = val + 1");
        assertThat(storage.getHead("dev")).contains(target.hash());
        assertThat(queryInt(DEV, "SELECT val FROM sales.keeper WHERE id = 1")).isEqualTo(11);
        assertThat(introspector.introspect("dev").getTables().get("sales.keeper").getColumns()).containsKey("tmp");
        assertThat(base.hash()).isNotBlank();
    }

    @Test
    void postgresFeatureNotSupportedErrorIsReportedAndTheConnectionSurvives() {
        baseline();
        // SQLSTATE 0A000: the column is read by sales.v_orders
        assertThatThrownBy(() -> vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("alter under view", "bob",
                "ALTER TABLE sales.orders ALTER COLUMN amount TYPE numeric(20,2);", null, false)))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("used by a view");

        CommitResult next = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("next", "bob",
                "ALTER TABLE sales.orders ADD COLUMN coupon text;", null, false));
        assertThat(next.changes()).extracting(ChangeItem::getObjectName).containsExactly("sales.orders.coupon");
    }

    @Test
    void hardResetToAnotherLineRevertsAndAppliesCommits() {
        CommitNode c1 = baseline();
        CommitNode c2 = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Line A1", "alice",
                "CREATE TABLE sales.line_a (id int PRIMARY KEY);", null, false)).commit();
        CommitNode c3 = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Line A2", "alice",
                "CREATE TABLE sales.line_b (id int PRIMARY KEY);", null, false)).commit();
        // move the active line back to the fork and create another line
        vc.rollbackToCommit("dev", c1.hash(), null);
        assertThat(storage.getHead("dev")).contains(c1.hash());
        CommitNode d2 = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Line B1", "bob",
                "CREATE TABLE sales.line_c (id int PRIMARY KEY);", null, false)).commit();
        assertThat(d2.parentHash()).isEqualTo(c1.hash());

        RollbackPlan plan = vc.getRollbackPlan("dev", c3.hash());
        assertThat(plan.commitsToRevert()).extracting(CommitNode::hash).containsExactly(d2.hash());
        assertThat(plan.commitsToApply()).extracting(CommitNode::hash).containsExactly(c2.hash(), c3.hash());
        assertThat(plan.rollbackSql())
                .contains("-- >>> revert " + d2.hash().substring(0, 7))
                .contains("-- >>> apply " + c2.hash().substring(0, 7))
                .contains("-- >>> apply " + c3.hash().substring(0, 7))
                .contains("DROP TABLE sales.line_c")
                .contains("CREATE TABLE sales.line_a")
                .contains("CREATE TABLE sales.line_b");

        RollbackResult reset = vc.rollbackToCommit("dev", c3.hash(), null);
        assertThat(reset.verified()).isTrue();
        assertThat(reset.revertedCommits()).extracting(CommitNode::hash).containsExactly(d2.hash());
        assertThat(reset.appliedCommits()).extracting(CommitNode::hash).containsExactly(c2.hash(), c3.hash());
        assertThat(storage.getHead("dev")).contains(c3.hash());
        assertThat(introspector.introspect("dev").getTables())
                .containsKey("sales.line_a")
                .containsKey("sales.line_b")
                .doesNotContainKey("sales.line_c");
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();
        // both lines stay in the local history
        assertThat(storage.getCommitGraph("dev").commits()).extracting(CommitNode::hash)
                .contains(c1.hash(), c2.hash(), c3.hash(), d2.hash());

        // a target ahead of the current HEAD: no reverts, only the target commit is applied
        vc.rollbackToCommit("dev", c2.hash(), null);
        RollbackPlan forward = vc.getRollbackPlan("dev", c3.hash());
        assertThat(forward.commitsToRevert()).isEmpty();
        assertThat(forward.commitsToApply()).extracting(CommitNode::hash).containsExactly(c3.hash());
        RollbackResult forwardReset = vc.rollbackToCommit("dev", c3.hash(), null);
        assertThat(forwardReset.verified()).isTrue();
        assertThat(forwardReset.revertedCommits()).isEmpty();
        assertThat(forwardReset.appliedCommits()).extracting(CommitNode::hash).containsExactly(c3.hash());
        assertThat(storage.getHead("dev")).contains(c3.hash());
        assertThat(introspector.introspect("dev").getTables())
                .containsKey("sales.line_a")
                .containsKey("sales.line_b")
                .doesNotContainKey("sales.line_c");
    }

    @Test
    void softResetKeepsTheDatabaseAndShowsTheChangesAsUncommitted() throws Exception {
        CommitNode c1 = baseline();
        CommitNode c2 = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Soft reset c2", "alice",
                "CREATE TABLE sales.soft_reset_c2 (id int PRIMARY KEY);", null, false)).commit();
        CommitNode c3 = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Soft reset c3", "alice",
                "CREATE TABLE sales.soft_reset_c3 (id int PRIMARY KEY);", null, false)).commit();
        // another environment with the same history must not move
        vc.pushCommitsToEnvironment("dev", "replica", null);
        assertThat(storage.getHead("replica")).contains(c3.hash());
        assertThat(vc.getWorkingTreeStatus("replica").diff().isHasChanges()).isFalse();

        sql(DEV, "CREATE TABLE sales.soft_reset_dirty (id int PRIMARY KEY)");

        SoftResetPlan plan = vc.getSoftResetPlan("dev", c2.hash());
        assertThat(plan.head()).isEqualTo(c3.hash());
        assertThat(plan.target().hash()).isEqualTo(c2.hash());
        assertThat(plan.commitsToLeave()).extracting(CommitNode::hash).containsExactly(c3.hash());
        assertThat(plan.commitsToEnter()).isEmpty();

        assertThatThrownBy(() -> vc.softResetToCommit("dev", new SoftResetRequest(c2.hash(), "0000")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(storage.getHead("dev")).contains(c3.hash());

        SoftResetResult reset = vc.softResetToCommit("dev", new SoftResetRequest(c2.hash(), c3.hash()));
        assertThat(reset.previousHead()).isEqualTo(c3.hash());
        assertThat(reset.newHead()).isEqualTo(c2.hash());
        assertThat(reset.commitsToLeave()).extracting(CommitNode::hash).containsExactly(c3.hash());
        assertThat(storage.getHead("dev")).contains(c2.hash());
        assertThat(storage.getHead("replica")).contains(c3.hash());
        assertThat(vc.getWorkingTreeStatus("replica").diff().isHasChanges()).isFalse();

        // no SQL ran: both commit tables and the already uncommitted table are still in the database
        assertThat(introspector.introspect("dev").getTables())
                .containsKey("sales.soft_reset_c2")
                .containsKey("sales.soft_reset_c3")
                .containsKey("sales.soft_reset_dirty");
        assertThat(vc.getWorkingTreeStatus("dev").diff().getChanges())
                .extracting(ChangeItem::getObjectName)
                .contains("sales.soft_reset_c3", "sales.soft_reset_dirty")
                .doesNotContain("sales.soft_reset_c2");
        assertThat(storage.getCommitGraph("dev").commits()).extracting(CommitNode::hash)
                .contains(c1.hash(), c2.hash(), c3.hash());

        // the earlier commit is still local, so the branch can be moved forward again
        SoftResetPlan forward = vc.getSoftResetPlan("dev", c3.hash());
        assertThat(forward.commitsToLeave()).isEmpty();
        assertThat(forward.commitsToEnter()).extracting(CommitNode::hash).containsExactly(c3.hash());
        vc.softResetToCommit("dev", new SoftResetRequest(c3.hash(), c2.hash()));
        assertThat(storage.getHead("dev")).contains(c3.hash());
        assertThat(vc.getWorkingTreeStatus("dev").diff().getChanges())
                .extracting(ChangeItem::getObjectName)
                .contains("sales.soft_reset_dirty")
                .doesNotContain("sales.soft_reset_c3", "sales.soft_reset_c2");
    }

    @Test
    void partialWorkingTreeCommitRecordsOnlyTheSelectedChanges() throws Exception {
        CommitNode c1 = baseline();
        sql(DEV, """
                CREATE TABLE sales.partial_selected (id int PRIMARY KEY);
                CREATE TABLE sales.partial_left (id int PRIMARY KEY);
                ALTER TABLE sales.orders ADD COLUMN partial_selected_col text;
                ALTER TABLE sales.orders ADD COLUMN partial_left_col text;
                """);
        WorkingTreeStatus before = vc.getWorkingTreeStatus("dev");
        List<ChangeItem> changes = before.diff().getChanges();
        List<Integer> selection = List.of(
                indexOf(changes, "sales.partial_selected"),
                indexOf(changes, "sales.orders.partial_selected_col"));

        assertThatThrownBy(() -> vc.commitWorkingTree("dev", new CommitRequest("Stale", "alice", null, null,
                c1.hash(), null, selection, changes.size() + 1)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> vc.commitWorkingTree("dev", new CommitRequest("Bad index", "alice", null, null,
                c1.hash(), null, List.of(changes.size()), changes.size())))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThat(storage.getHead("dev")).contains(c1.hash());

        CommitResult result = vc.commitWorkingTree("dev", new CommitRequest("Partial", "alice", null, null,
                c1.hash(), null, selection, changes.size()));

        assertThat(result.commit().parentHash()).isEqualTo(c1.hash());
        assertThat(result.changes()).extracting(ChangeItem::getObjectName)
                .contains("sales.partial_selected", "sales.orders.partial_selected_col")
                .doesNotContain("sales.partial_left", "sales.orders.partial_left_col");
        assertThat(result.remainingChanges()).isEqualTo(2);
        assertThat(storage.getHead("dev")).contains(result.commit().hash());
        assertThat(storage.readAuditLog("dev")).as("partial commit keeps the DDL log of uncommitted changes").isNotEmpty();
        assertThat(vc.getWorkingTreeStatus("dev").diff().getChanges())
                .extracting(ChangeItem::getObjectName)
                .containsExactlyInAnyOrder("sales.partial_left", "sales.orders.partial_left_col");

        // the live database was not changed: both tables and both columns are still there
        DatabaseSnapshot live = introspector.introspect("dev");
        assertThat(live.getTables()).containsKeys("sales.partial_selected", "sales.partial_left");
        assertThat(live.getTables().get("sales.orders").getColumns())
                .containsKeys("partial_selected_col", "partial_left_col");

        // the commit snapshot and its SQL contain only the selected changes
        CommitDetails details = vc.getCommit("dev", result.commit().hash());
        assertThat(details.schemaSnapshot().getTables())
                .containsKey("sales.partial_selected")
                .doesNotContainKey("sales.partial_left");
        assertThat(details.schemaSnapshot().getTables().get("sales.orders").getColumns())
                .containsKey("partial_selected_col")
                .doesNotContainKey("partial_left_col");
        assertThat(details.upSql()).contains("CREATE TABLE sales.partial_selected", "partial_selected_col")
                .doesNotContain("sales.partial_left", "partial_left_col");

        // the remaining changes can be committed afterwards
        CommitResult rest = vc.commitWorkingTree("dev", new CommitRequest("Rest", "alice", null, null,
                result.commit().hash(), null, null, 2));
        assertThat(rest.remainingChanges()).isZero();
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();
        assertThat(storage.getHead("dev")).contains(rest.commit().hash());
        assertThat(storage.getCommitGraph("dev").commits()).extracting(CommitNode::hash)
                .contains(c1.hash(), result.commit().hash(), rest.commit().hash());
    }

    @Test
    void partialCommitRestoresUnselectedColumnMetadataWithoutCheckingLiveNulls() throws Exception {
        baseline();
        vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Table with nullable columns", "alice",
                "CREATE TABLE sales.partial_nullable (id int PRIMARY KEY, keep_me text NOT NULL, "
                        + "first_left text NOT NULL, second_left text NOT NULL);\n"
                        + "INSERT INTO sales.partial_nullable VALUES (1, 'keep', 'first', 'second');", null, false));
        sql(DEV, """
                ALTER TABLE sales.partial_nullable ALTER COLUMN keep_me DROP NOT NULL;
                ALTER TABLE sales.partial_nullable ALTER COLUMN first_left DROP NOT NULL;
                ALTER TABLE sales.partial_nullable ALTER COLUMN second_left DROP NOT NULL;
                UPDATE sales.partial_nullable SET keep_me = NULL, first_left = NULL, second_left = NULL;
                CREATE TABLE sales.partial_nullable_left (id int PRIMARY KEY);
                """);

        WorkingTreeStatus before = vc.getWorkingTreeStatus("dev");
        List<ChangeItem> changes = before.diff().getChanges();
        assertThat(changes).extracting(ChangeItem::getObjectName).containsExactlyInAnyOrder(
                "sales.partial_nullable.keep_me",
                "sales.partial_nullable.first_left",
                "sales.partial_nullable.second_left",
                "sales.partial_nullable_left");
        assertThat(changes).filteredOn(c -> c.getObjectType() == ObjectType.COLUMN)
                .allMatch(c -> c.getUpSql().contains("DROP NOT NULL"));
        String head = before.head();

        CommitResult result = vc.commitWorkingTree("dev", new CommitRequest("Keep one nullable column", "alice",
                null, null, head, null,
                List.of(indexOf(changes, "sales.partial_nullable.keep_me")), changes.size()));

        assertThat(result.commit().parentHash()).isEqualTo(head);
        assertThat(result.changes()).extracting(ChangeItem::getObjectName)
                .containsExactly("sales.partial_nullable.keep_me");
        assertThat(result.remainingChanges()).isEqualTo(3);
        assertThat(vc.getWorkingTreeStatus("dev").diff().getChanges())
                .extracting(ChangeItem::getObjectName)
                .containsExactlyInAnyOrder("sales.partial_nullable.first_left",
                        "sales.partial_nullable.second_left", "sales.partial_nullable_left");

        // The commit snapshot has the selected column nullable and the other two still NOT NULL.
        DatabaseSnapshot committed = vc.getCommit("dev", result.commit().hash()).schemaSnapshot();
        assertThat(committed.getTables().get("sales.partial_nullable").getColumns().get("keep_me").isNullable())
                .isTrue();
        assertThat(committed.getTables().get("sales.partial_nullable").getColumns().get("first_left").isNullable())
                .isFalse();
        assertThat(committed.getTables().get("sales.partial_nullable").getColumns().get("second_left").isNullable())
                .isFalse();
        assertThat(committed.getTables()).doesNotContainKey("sales.partial_nullable_left");

        // No DDL was run against the live table: the columns are still nullable and the NULLs are intact.
        DatabaseSnapshot live = introspector.introspect("dev");
        assertThat(live.getTables().get("sales.partial_nullable").getColumns().get("keep_me").isNullable()).isTrue();
        assertThat(live.getTables().get("sales.partial_nullable").getColumns().get("first_left").isNullable()).isTrue();
        assertThat(live.getTables().get("sales.partial_nullable").getColumns().get("second_left").isNullable()).isTrue();
        assertThat(queryInt(DEV, "SELECT count(*) FROM sales.partial_nullable WHERE keep_me IS NULL "
                + "AND first_left IS NULL AND second_left IS NULL")).isEqualTo(1);

        CommitResult rest = vc.commitWorkingTree("dev", new CommitRequest("Commit the other nullable columns",
                "alice", null, null, result.commit().hash(), null, null, 3));
        assertThat(rest.remainingChanges()).isZero();
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();
    }

    @Test
    void partialCommitRestoresUnselectedConstraintsAndIndexesFromHead() throws Exception {
        baseline();
        vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Table with guards", "alice",
                "CREATE TABLE sales.partial_guarded (id int PRIMARY KEY, amount int NOT NULL, code text);\n"
                        + "ALTER TABLE sales.partial_guarded ADD CONSTRAINT partial_amount_check CHECK (amount > 0);\n"
                        + "CREATE UNIQUE INDEX partial_code_uniq ON sales.partial_guarded (code);\n"
                        + "INSERT INTO sales.partial_guarded VALUES (1, 5, 'a');", null, false));
        sql(DEV, """
                ALTER TABLE sales.partial_guarded DROP CONSTRAINT partial_amount_check;
                DROP INDEX sales.partial_code_uniq;
                INSERT INTO sales.partial_guarded VALUES (2, -10, 'a');
                CREATE TABLE sales.partial_guarded_selected (id int PRIMARY KEY);
                """);

        WorkingTreeStatus before = vc.getWorkingTreeStatus("dev");
        List<ChangeItem> changes = before.diff().getChanges();
        assertThat(changes).extracting(ChangeItem::getObjectName).containsExactlyInAnyOrder(
                "sales.partial_guarded.partial_amount_check",
                "sales.partial_code_uniq",
                "sales.partial_guarded_selected");
        ChangeItem constraint = changes.stream()
                .filter(c -> c.getObjectName().equals("sales.partial_guarded.partial_amount_check"))
                .findFirst().orElseThrow();
        assertThat(constraint.getChangeType()).isEqualTo(ChangeType.DELETED);
        assertThat(constraint.getObjectType()).isEqualTo(ObjectType.CONSTRAINT);
        ChangeItem index = changes.stream()
                .filter(c -> c.getObjectName().equals("sales.partial_code_uniq"))
                .findFirst().orElseThrow();
        assertThat(index.getChangeType()).isEqualTo(ChangeType.DELETED);
        assertThat(index.getObjectType()).isEqualTo(ObjectType.INDEX);

        CommitResult result = vc.commitWorkingTree("dev", new CommitRequest("Select only the new table", "alice",
                null, null, before.head(), null,
                List.of(indexOf(changes, "sales.partial_guarded_selected")), changes.size()));

        assertThat(result.changes()).extracting(ChangeItem::getObjectName)
                .containsExactly("sales.partial_guarded_selected");
        assertThat(result.remainingChanges()).isEqualTo(2);
        DatabaseSnapshot committed = vc.getCommit("dev", result.commit().hash()).schemaSnapshot();
        TableModel guarded = committed.getTables().get("sales.partial_guarded");
        assertThat(guarded.getConstraints()).containsKey("partial_amount_check");
        assertThat(guarded.getIndexes()).containsKey("partial_code_uniq");

        // The live table stays without the constraint and the unique index: the invalid rows are untouched.
        DatabaseSnapshot live = introspector.introspect("dev");
        assertThat(live.getTables().get("sales.partial_guarded").getConstraints())
                .doesNotContainKey("partial_amount_check");
        assertThat(live.getTables().get("sales.partial_guarded").getIndexes())
                .doesNotContainKey("partial_code_uniq");
        assertThat(queryInt(DEV, "SELECT count(*) FROM sales.partial_guarded")).isEqualTo(2);
        assertThat(vc.getWorkingTreeStatus("dev").diff().getChanges()).extracting(ChangeItem::getObjectName)
                .containsExactlyInAnyOrder("sales.partial_guarded.partial_amount_check", "sales.partial_code_uniq");

        CommitResult rest = vc.commitWorkingTree("dev", new CommitRequest("Commit the dropped guards", "alice",
                null, null, result.commit().hash(), null, null, 2));
        assertThat(rest.remainingChanges()).isZero();
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();
    }

    @Test
    void partialCommitLeavesAnUnselectedEnumValueInTheWorkingTree() throws Exception {
        baseline();
        vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Enum", "alice",
                "CREATE TYPE sales.partial_state AS ENUM ('a');", null, false));
        sql(DEV, "ALTER TYPE sales.partial_state ADD VALUE 'b'");
        sql(DEV, "CREATE TABLE sales.partial_enum_other (id int)");
        List<ChangeItem> changes = vc.getWorkingTreeStatus("dev").diff().getChanges();
        String head = storage.getHead("dev").orElseThrow();

        CommitResult result = vc.commitWorkingTree("dev", new CommitRequest("Partial enum", "alice", null, null,
                head, null, List.of(indexOf(changes, "sales.partial_enum_other")), changes.size()));
        assertThat(result.changes()).extracting(ChangeItem::getObjectName).containsExactly("sales.partial_enum_other");
        assertThat(result.remainingChanges()).isEqualTo(1);
        assertThat(vc.getCommit("dev", result.commit().hash()).schemaSnapshot()
                .getEnumTypes().get("sales.partial_state").getValues()).containsExactly("a");
        assertThat(introspector.introspect("dev").getEnumTypes().get("sales.partial_state").getValues())
                .containsExactly("a", "b");
        assertThat(vc.getWorkingTreeStatus("dev").diff().getChanges()).extracting(ChangeItem::getObjectName)
                .containsExactly("sales.partial_state");
    }

    @Test
    void partialCommitRevertsUnselectedFunctionViewSequenceAndEnumOnlyInTheSnapshot() throws Exception {
        baseline();
        CommitNode headCommit = vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Routines for partial commit",
                "alice", "CREATE FUNCTION sales.partial_fn(v integer) RETURNS integer LANGUAGE sql AS 'SELECT $1';\n"
                        + "CREATE VIEW sales.partial_view AS SELECT 1 AS value;\n"
                        + "CREATE SEQUENCE sales.partial_seq;\n"
                        + "CREATE TYPE sales.partial_enum AS ENUM ('a');", null, false)).commit();
        DatabaseSnapshot head = vc.getCommit("dev", headCommit.hash()).schemaSnapshot();
        FunctionModel baseFunction = head.getFunctions().values().stream()
                .filter(f -> "partial_fn".equals(f.getName())).findFirst().orElseThrow();
        String functionKey = baseFunction.getKey();

        sql(DEV, "CREATE OR REPLACE FUNCTION sales.partial_fn(v integer) RETURNS integer LANGUAGE sql AS 'SELECT $1 + 1'");
        sql(DEV, "CREATE OR REPLACE VIEW sales.partial_view AS SELECT 2 AS value");
        sql(DEV, "ALTER SEQUENCE sales.partial_seq INCREMENT BY 5");
        sql(DEV, "ALTER TYPE sales.partial_enum ADD VALUE 'b'");
        sql(DEV, "CREATE TABLE sales.partial_objects_selected (id int PRIMARY KEY)");

        WorkingTreeStatus wt = vc.getWorkingTreeStatus("dev");
        List<ChangeItem> changes = wt.diff().getChanges();
        assertThat(changes).extracting(ChangeItem::getObjectName)
                .contains(functionKey, "sales.partial_view", "sales.partial_seq", "sales.partial_enum",
                        "sales.partial_objects_selected");
        CommitResult result = vc.commitWorkingTree("dev", new CommitRequest("Only the new table", "alice",
                null, null, wt.head(), null, List.of(indexOf(changes, "sales.partial_objects_selected")),
                changes.size()));

        assertThat(result.changes()).extracting(ChangeItem::getObjectName)
                .containsExactly("sales.partial_objects_selected");
        assertThat(result.remainingChanges()).isEqualTo(4);
        DatabaseSnapshot committed = vc.getCommit("dev", result.commit().hash()).schemaSnapshot();
        assertThat(committed.getFunctions().get(functionKey).getDefinition()).isEqualTo(baseFunction.getDefinition());
        assertThat(committed.getViews().get("sales.partial_view").getDefinition())
                .isEqualTo(head.getViews().get("sales.partial_view").getDefinition());
        assertThat(committed.getSequences().get("sales.partial_seq").getIncrementBy())
                .isEqualTo(head.getSequences().get("sales.partial_seq").getIncrementBy());
        assertThat(committed.getEnumTypes().get("sales.partial_enum").getValues()).containsExactly("a");
        assertThat(committed.getTables()).containsKey("sales.partial_objects_selected");

        DatabaseSnapshot live = introspector.introspect("dev");
        assertThat(live.getFunctions().get(functionKey).getDefinition()).isNotEqualTo(baseFunction.getDefinition());
        assertThat(live.getViews().get("sales.partial_view").getDefinition())
                .isNotEqualTo(head.getViews().get("sales.partial_view").getDefinition());
        assertThat(live.getSequences().get("sales.partial_seq").getIncrementBy()).isEqualTo(5);
        assertThat(live.getEnumTypes().get("sales.partial_enum").getValues()).containsExactly("a", "b");
        assertThat(vc.getWorkingTreeStatus("dev").diff().getChanges()).extracting(ChangeItem::getObjectName)
                .containsExactlyInAnyOrder(functionKey, "sales.partial_view", "sales.partial_seq",
                        "sales.partial_enum");

        CommitResult rest = vc.commitWorkingTree("dev", new CommitRequest("Commit the types and routines", "alice",
                null, null, result.commit().hash(), null, null, 4));
        assertThat(rest.remainingChanges()).isZero();
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();
    }

    @Test
    void partialCommitDoesNotTakeLocksForUnselectedStructuralChanges() throws Exception {
        baseline();
        sql(DEV, "CREATE TABLE sales.partial_lock_selected (id int PRIMARY KEY)");
        sql(DEV, "CREATE TABLE sales.partial_lock_unselected (id int PRIMARY KEY)");
        WorkingTreeStatus wt = vc.getWorkingTreeStatus("dev");
        List<ChangeItem> changes = wt.diff().getChanges();
        assertThat(changes).extracting(ChangeItem::getObjectName)
                .containsExactlyInAnyOrder("sales.partial_lock_selected", "sales.partial_lock_unselected");

        try (Connection locker = DriverManager.getConnection(url(DEV), USER, PASSWORD)) {
            locker.setAutoCommit(false);
            try (Statement st = locker.createStatement()) {
                st.execute("LOCK TABLE sales.partial_lock_unselected IN ACCESS SHARE MODE");
            }
            CommitResult result = vc.commitWorkingTree("dev", new CommitRequest("Only the unlocked table", "alice",
                    null, null, wt.head(), null, List.of(indexOf(changes, "sales.partial_lock_selected")),
                    changes.size()));
            assertThat(result.changes()).extracting(ChangeItem::getObjectName)
                    .containsExactly("sales.partial_lock_selected");
            assertThat(result.remainingChanges()).isEqualTo(1);
            assertThat(vc.getCommit("dev", result.commit().hash()).schemaSnapshot().getTables())
                    .containsKey("sales.partial_lock_selected")
                    .doesNotContainKey("sales.partial_lock_unselected");
            assertThat(introspector.introspect("dev").getTables())
                    .containsKeys("sales.partial_lock_selected", "sales.partial_lock_unselected");
            locker.rollback();
        }
        assertThat(vc.getWorkingTreeStatus("dev").diff().getChanges()).extracting(ChangeItem::getObjectName)
                .containsExactly("sales.partial_lock_unselected");
        CommitResult rest = vc.commitWorkingTree("dev", new CommitRequest("Commit the other table", "alice",
                null, null, storage.getHead("dev").orElseThrow(), null, null, 1));
        assertThat(rest.remainingChanges()).isZero();
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();
    }

    @Test
    void partialCommitOnALinkedEnvironmentUsesHeadNamesAndIgnoresForeignOids() throws Exception {
        sql(DEV, """
                CREATE SCHEMA cross_src;
                CREATE TABLE sales.cross_parent (id int PRIMARY KEY);
                CREATE TABLE sales.cross_child (id int PRIMARY KEY, parent_id int,
                    CONSTRAINT cross_child_parent_fk FOREIGN KEY (parent_id) REFERENCES sales.cross_parent(id) ON DELETE RESTRICT);
                CREATE TABLE cross_src.cross_table (id int PRIMARY KEY);
                CREATE SEQUENCE cross_src.cross_seq;
                """);
        CommitNode c1 = baseline();
        vc.pushCommitsToEnvironment("dev", "replica", null);
        assertThat(storage.getHead("replica")).contains(c1.hash());
        DatabaseSnapshot head = vc.getCommit("replica", c1.hash()).schemaSnapshot();
        DatabaseSnapshot liveBefore = introspector.introspect("replica");
        assertThat(DatabaseSnapshot.sameDatabase(head.getSourceDatabaseId(), liveBefore.getSourceDatabaseId())).isFalse();
        assertThat(vc.getWorkingTreeStatus("replica").diff().isHasChanges()).isFalse();

        sql(REPLICA, "ALTER TABLE sales.cross_child DROP CONSTRAINT cross_child_parent_fk");
        sql(REPLICA, "ALTER TABLE sales.cross_child ADD CONSTRAINT cross_child_parent_fk "
                + "FOREIGN KEY (parent_id) REFERENCES sales.cross_parent(id) ON DELETE CASCADE");
        sql(REPLICA, "ALTER TABLE cross_src.cross_table SET SCHEMA public");
        sql(REPLICA, "ALTER SEQUENCE cross_src.cross_seq SET SCHEMA public");
        sql(REPLICA, "CREATE TABLE public.cross_selected (id int PRIMARY KEY)");

        WorkingTreeStatus wt = vc.getWorkingTreeStatus("replica");
        List<ChangeItem> changes = wt.diff().getChanges();
        assertThat(changes).extracting(ChangeItem::getObjectName)
                .contains("sales.cross_child.cross_child_parent_fk", "public.cross_table",
                        "public.cross_seq", "public.cross_selected");
        CommitResult result = vc.commitWorkingTree("replica", new CommitRequest("Only the selected table", "alice",
                null, null, wt.head(), null, List.of(indexOf(changes, "public.cross_selected")), changes.size()));

        assertThat(result.changes()).extracting(ChangeItem::getObjectName).containsExactly("public.cross_selected");
        assertThat(result.remainingChanges()).isEqualTo(changes.size() - 1);
        DatabaseSnapshot committed = vc.getCommit("replica", result.commit().hash()).schemaSnapshot();
        assertThat(committed.getTables()).containsKeys("cross_src.cross_table", "public.cross_selected")
                .doesNotContainKey("public.cross_table");
        assertThat(committed.getSequences()).containsKey("cross_src.cross_seq")
                .doesNotContainKey("public.cross_seq");
        assertThat(committed.getTables().get("sales.cross_child").getConstraints()
                .get("cross_child_parent_fk").getDefinition()).contains("ON DELETE RESTRICT");

        DatabaseSnapshot liveAfter = introspector.introspect("replica");
        assertThat(liveAfter.getTables()).containsKey("public.cross_table").doesNotContainKey("cross_src.cross_table");
        assertThat(liveAfter.getSequences()).containsKey("public.cross_seq").doesNotContainKey("cross_src.cross_seq");
        assertThat(liveAfter.getTables().get("sales.cross_child").getConstraints()
                .get("cross_child_parent_fk").getDefinition()).contains("ON DELETE CASCADE");
        assertThat(vc.getWorkingTreeStatus("replica").diff().getChanges()).extracting(ChangeItem::getObjectName)
                .containsExactlyInAnyOrder("sales.cross_child.cross_child_parent_fk",
                        "public.cross_table", "public.cross_seq");
    }

    @Test
    void partialCommitRestoresUnselectedDroppedTableAndColumnOnlyInTheSnapshot() throws Exception {
        baseline();
        vc.executeAndCommitSql("dev", new ExecuteMigrationRequest("Rows for partial drops", "alice",
                "CREATE TABLE sales.partial_dropped_table (id int PRIMARY KEY);\n"
                        + "CREATE TABLE sales.partial_dropped_column (id int PRIMARY KEY, legacy text NOT NULL);\n"
                        + "INSERT INTO sales.partial_dropped_column VALUES (1, 'keep');", null, false));
        sql(DEV, "DROP TABLE sales.partial_dropped_table");
        sql(DEV, "ALTER TABLE sales.partial_dropped_column DROP COLUMN legacy");
        sql(DEV, "CREATE TABLE sales.partial_drops_selected (id int PRIMARY KEY)");

        WorkingTreeStatus wt = vc.getWorkingTreeStatus("dev");
        List<ChangeItem> changes = wt.diff().getChanges();
        assertThat(changes).extracting(ChangeItem::getObjectName)
                .containsExactlyInAnyOrder("sales.partial_dropped_table",
                        "sales.partial_dropped_column.legacy", "sales.partial_drops_selected");
        CommitResult result = vc.commitWorkingTree("dev", new CommitRequest("Only the new table", "alice",
                null, null, wt.head(), null, List.of(indexOf(changes, "sales.partial_drops_selected")),
                changes.size()));

        assertThat(result.changes()).extracting(ChangeItem::getObjectName)
                .containsExactly("sales.partial_drops_selected");
        assertThat(result.remainingChanges()).isEqualTo(2);
        DatabaseSnapshot committed = vc.getCommit("dev", result.commit().hash()).schemaSnapshot();
        assertThat(committed.getTables()).containsKey("sales.partial_dropped_table");
        assertThat(committed.getTables().get("sales.partial_dropped_column").getColumns())
                .containsKey("legacy");
        assertThat(introspector.introspect("dev").getTables()).doesNotContainKey("sales.partial_dropped_table");
        assertThat(introspector.introspect("dev").getTables().get("sales.partial_dropped_column").getColumns())
                .doesNotContainKey("legacy");
        assertThat(vc.getWorkingTreeStatus("dev").diff().getChanges()).extracting(ChangeItem::getObjectName)
                .containsExactlyInAnyOrder("sales.partial_dropped_table", "sales.partial_dropped_column.legacy");

        CommitResult rest = vc.commitWorkingTree("dev", new CommitRequest("Commit the drops", "alice",
                null, null, result.commit().hash(), null, null, 2));
        assertThat(rest.remainingChanges()).isZero();
        assertThat(vc.getWorkingTreeStatus("dev").diff().isHasChanges()).isFalse();
    }

    private static int indexOf(List<ChangeItem> changes, String name) {
        for (int i = 0; i < changes.size(); i++) {
            if (changes.get(i).getObjectName().equals(name)) {
                return i;
            }
        }
        throw new AssertionError(name + " not in " + changes.stream().map(ChangeItem::getObjectName).toList());
    }
}
