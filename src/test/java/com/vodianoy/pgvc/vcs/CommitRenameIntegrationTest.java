package com.vodianoy.pgvc.vcs;

import com.vodianoy.pgvc.common.ApiException;
import com.vodianoy.pgvc.environment.Environment;
import com.vodianoy.pgvc.storage.CommitNode;
import com.vodianoy.pgvc.support.TestDatabases;
import com.vodianoy.pgvc.support.TestDatabases.Services;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static com.vodianoy.pgvc.support.TestDatabases.envId;
import static com.vodianoy.pgvc.support.TestDatabases.recreate;
import static com.vodianoy.pgvc.support.TestDatabases.sql;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Renaming a commit updates every environment that shares its stable hash. */
@EnabledIfEnvironmentVariable(named = "PGVC_TEST_JDBC_URL", matches = ".+")
class CommitRenameIntegrationTest {

    private static final String DEV_DB = "pgvc_rename_dev";
    private static final String PROD_DB = "pgvc_rename_prod";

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

    private CommitNode execute(String env, String message, String sql) {
        return s.vc.executeAndCommitSql(env, new ExecuteMigrationRequest(message, "tester", sql, null, false)).commit();
    }

    @Test
    void renameUpdatesTheMessageAndDescriptionInEveryEnvironmentWithoutChangingTheHash() throws Exception {
        CommitNode baseline = s.vc.commitWorkingTree(dev, new CommitRequest("Baseline", "alice", null, null, null))
                .commit();
        CommitNode shared = execute(dev, "Notes", "CREATE TABLE sales.notes (id int PRIMARY KEY, body text);");
        s.vc.pushCommitsToEnvironment(dev, prod, null);
        assertThat(s.storage.getHead(dev)).contains(shared.hash());
        assertThat(s.storage.getHead(prod)).contains(shared.hash());

        RenameCommitResult result = s.rename.rename(shared.hash(),
                new RenameCommitRequest("  Add sales notes  ", "  ticket VB-42\nkeep the body text  "));

        assertThat(result.commit().hash()).isEqualTo(shared.hash());
        assertThat(result.commit().parentHash()).isEqualTo(shared.parentHash());
        assertThat(result.commit().author()).isEqualTo(shared.author());
        assertThat(result.commit().createdAt()).isEqualTo(shared.createdAt());
        assertThat(result.commit().message()).isEqualTo("Add sales notes");
        assertThat(result.commit().description()).isEqualTo("ticket VB-42\nkeep the body text");
        assertThat(result.environmentIds()).containsExactlyInAnyOrder(dev, prod);

        for (String env : new String[]{dev, prod}) {
            var stored = s.storage.requireCommit(env, shared.hash());
            assertThat(stored.getMessage()).isEqualTo("Add sales notes");
            assertThat(stored.getDescription()).isEqualTo("ticket VB-42\nkeep the body text");
            assertThat(stored.getParentHash()).isEqualTo(shared.parentHash());
            assertThat(s.storage.getHead(env)).contains(shared.hash());
        }
        assertThat(s.storage.requireCommit(dev, baseline.hash()).getMessage()).isEqualTo("Baseline");
        assertThat(s.storage.getCommitGraph(dev).commits())
                .anySatisfy(c -> assertThat(c.message()).isEqualTo("Add sales notes"));

        // The summary is single-line in the UI; a blank description clears it again.
        s.rename.rename(shared.hash(), new RenameCommitRequest("Add notes table", " \n "));
        assertThat(s.storage.requireCommit(prod, shared.hash()).getMessage()).isEqualTo("Add notes table");
        assertThat(s.storage.requireCommit(prod, shared.hash()).getDescription()).isNull();
    }

    @Test
    void blankMessageIsRejectedAndNothingChanges() throws Exception {
        s.vc.commitWorkingTree(dev, new CommitRequest("Baseline", "alice", null, null, null)).commit();
        CommitNode c = execute(dev, "Notes", "CREATE TABLE sales.notes (id int PRIMARY KEY, body text);");
        s.vc.pushCommitsToEnvironment(dev, prod, null);

        assertThatThrownBy(() -> s.rename.rename(c.hash(), new RenameCommitRequest("   ", "details")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getMessage()).contains("message is required"));
        assertThat(s.storage.requireCommit(dev, c.hash()).getMessage()).isEqualTo("Notes");
        assertThat(s.storage.requireCommit(prod, c.hash()).getMessage()).isEqualTo("Notes");
    }

    @Test
    void renameIsBlockedWhileAnotherEnvironmentIsUnreachable() throws Exception {
        s.vc.commitWorkingTree(dev, new CommitRequest("Baseline", "alice", null, null, null)).commit();
        CommitNode c = execute(dev, "Notes", "CREATE TABLE sales.notes (id int PRIMARY KEY, body text);");
        s.environments.addEnvironment(Environment.builder()
                .name("Down").jdbcUrl("jdbc:postgresql://127.0.0.1:1/down?connectTimeout=1")
                .username("nobody").password("nobody").build());

        assertThatThrownBy(() -> s.rename.rename(c.hash(), new RenameCommitRequest("Renamed", null)))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getMessage()).contains("Down").contains("cannot be reached"));

        assertThat(s.storage.requireCommit(dev, c.hash()).getMessage()).isEqualTo("Notes");
    }

    @Test
    void unknownCommitIsNotFound() {
        assertThatThrownBy(() -> s.rename.rename("0123456789abcdef", new RenameCommitRequest("Renamed", null)))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getMessage()).contains("was not found in any reachable environment"));
    }
}
