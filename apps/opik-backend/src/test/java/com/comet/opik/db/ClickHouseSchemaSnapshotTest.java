package com.comet.opik.db;

import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClickHouseSchemaSnapshot;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.utils.template.TemplateUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A server that gets the saved schema must hold what a server that replayed the changelog holds: every table and view
 * as the server defines it, and the rows the migrations left, the Liquibase changelog tables included, so Liquibase
 * finds nothing to apply on it.
 * <p>
 * Each server has its own network and ZooKeeper: two servers on one ZooKeeper would share replica paths.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClickHouseSchemaSnapshotTest {

    /** {@code -- next statement} separates the statements of a snapshot file; it is not run as SQL. */
    private static final String SMALL_SNAPSHOT = withDatabase("""
            CREATE DATABASE <database>
            -- next statement
            CREATE TABLE <database>.loaded (id UInt8) ENGINE = MergeTree ORDER BY id
            -- next statement
            INSERT INTO <database>.loaded VALUES (1)""");

    /**
     * The definition of every table and view (columns, codecs, keys, TTL, indices and projections are part of it), and
     * what a migration could create outside the saved databases: another database, a function.
     */
    private static final List<String> SCHEMA_QUERIES = List.of("""
            SELECT database, name, engine, engine_full, create_table_query, as_select, comment
            FROM system.tables WHERE database IN (<databases:{database | '<database>'}; separator=", ">)
            AND NOT startsWith(name, '.inner') ORDER BY database, name
            """, """
            SELECT name, engine FROM system.databases
            WHERE name NOT IN ('system', 'INFORMATION_SCHEMA', 'information_schema') ORDER BY name
            """, """
            SELECT name, create_query FROM system.functions WHERE origin = 'SQLUserDefined' ORDER BY name
            """);

    private final List<GenericContainer<?>> containers = new ArrayList<>();
    private final ClickHouseContainer replayed = newServer();
    private final ClickHouseContainer restored = newServer();
    private final ClickHouseContainer emptied = newServer();
    private final ClickHouseContainer shared = newServer();

    @BeforeAll
    void startServers() {
        Startables.deepStart(containers).join();
    }

    @AfterAll
    void stopServers() {
        containers.forEach(GenericContainer::stop);
    }

    @Test
    void restoredServerHoldsWhatTheReplayBuilt(@TempDir Path directory) throws SQLException {
        Path snapshot = directory.resolve("snapshot.sql");
        ClickHouseSchemaSnapshot.migrate(replayed, snapshot,
                () -> MigrationUtils.runClickhouseChangelog(replayed, MigrationUtils.CLICKHOUSE_CHANGELOG_FILE));

        assertThat(ClickHouseSchemaSnapshot.restore(restored, snapshot)).isTrue();

        assertThat(MigrationUtils.unrunClickhouseChangeSetIds(restored)).isEmpty();
        assertThat(describe(restored)).isEqualTo(describe(replayed));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // Does not load
            """
                    CREATE TABLE default.left_by_the_snapshot (id UInt8) ENGINE = MergeTree ORDER BY id
                    -- next statement
                    not a statement""",
            // Loads, then the changelog fails on it
            """
                    CREATE DATABASE <database>
                    -- next statement
                    CREATE TABLE <database>.replayed (id UInt8)
                    ENGINE = ReplicatedMergeTree('/clickhouse/tables/{shard}/<database>/replayed', '{replica}') ORDER BY id
                    -- next statement
                    CREATE TABLE default.left_by_the_snapshot (id UInt8) ENGINE = MergeTree ORDER BY id"""})
    void badSnapshotIsReplacedAndTheServerEmptiedBeforeTheReplay(String badSnapshot, @TempDir Path directory)
            throws Exception {
        execute(emptied, withDatabase("DROP DATABASE IF EXISTS <database> SYNC"),
                "DROP TABLE IF EXISTS default.DATABASECHANGELOGLOCK SYNC");
        // The database of this test JVM, which differs between JVMs
        Path snapshot = Files.writeString(directory.resolve("snapshot.sql"), withDatabase(badSnapshot));

        // A short changelog stands in for the real one, whose replay the test above covers. The table is replicated
        // as the real ones are: the replay only works if emptying the server also removed its replica from ZooKeeper
        ClickHouseSchemaSnapshot.migrate(emptied, snapshot, () -> execute(emptied,
                withDatabase("CREATE DATABASE <database>"),
                withDatabase("""
                        CREATE TABLE <database>.replayed (id UInt8)
                        ENGINE = ReplicatedMergeTree('/clickhouse/tables/{shard}/<database>/replayed', '{replica}')
                        ORDER BY id
                        """),
                "CREATE TABLE default.DATABASECHANGELOGLOCK (ID Int64, LOCKED UInt8) ENGINE = MergeTree ORDER BY ID"));

        assertThat(query(emptied, TemplateUtils.newST("""
                SELECT database, name FROM system.tables
                WHERE database IN (<databases:{database | '<database>'}; separator=", ">) ORDER BY ALL""")
                .add("databases", ClickHouseSchemaSnapshot.databases(emptied)).render()))
                .containsExactly("default\tDATABASECHANGELOGLOCK", String.join("\t", DATABASE_NAME, "replayed"));
        assertThat(Files.readString(snapshot)).contains("replayed").doesNotContain("left_by_the_snapshot");
    }

    @Test
    void snapshotIsKeptWhenTheLoadFailsForAReasonOutsideIt(@TempDir Path directory) throws Exception {
        execute(shared, withDatabase("DROP DATABASE IF EXISTS <database> SYNC"),
                withDatabase("CREATE DATABASE <database>"));
        Path snapshot = Files.writeString(directory.resolve("snapshot.sql"), SMALL_SNAPSHOT);

        assertThat(ClickHouseSchemaSnapshot.restore(shared, snapshot)).isFalse();

        assertThat(Files.readString(snapshot)).isEqualTo(SMALL_SNAPSHOT);
    }

    @Test
    void twoMigrationsOfOneServerAtOnceLoadTheSnapshotOnce(@TempDir Path directory) throws Exception {
        execute(shared, withDatabase("DROP DATABASE IF EXISTS <database> SYNC"));
        // Both migrations find the server empty before either one loads a table
        String slowSnapshot = TemplateUtils.newST("""
                SELECT sleep(2)
                -- next statement
                <snapshot>""").add("snapshot", SMALL_SNAPSHOT).render();
        Path snapshot = Files.writeString(directory.resolve("snapshot.sql"), slowSnapshot);
        // Works on the loaded schema and on an empty server; it adds no row, so a replay leaves the table empty
        Runnable changelog = () -> execute(shared, withDatabase("CREATE DATABASE IF NOT EXISTS <database>"),
                withDatabase("CREATE TABLE IF NOT EXISTS <database>.loaded (id UInt8) ENGINE = MergeTree ORDER BY id"));
        var start = new CyclicBarrier(2);
        Runnable migration = () -> {
            try {
                start.await();
            } catch (InterruptedException | BrokenBarrierException exception) {
                throw new IllegalStateException(exception);
            }
            ClickHouseSchemaSnapshot.migrate(shared, snapshot, changelog);
        };

        // Two threads of their own: the barrier would wait forever on a pool that runs one task at a time
        try (var threads = Executors.newFixedThreadPool(2)) {
            CompletableFuture.allOf(CompletableFuture.runAsync(migration, threads),
                    CompletableFuture.runAsync(migration, threads)).get(60, TimeUnit.SECONDS);
        }

        assertThat(query(shared, withDatabase("SELECT id FROM <database>.loaded"))).containsExactly("1");
        assertThat(Files.readString(snapshot)).isEqualTo(slowSnapshot);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // The name of the database is replaced in the comments too
            "CREATE TABLE <database>.copied (id UInt8 COMMENT 'from <database>') ENGINE = MergeTree ORDER BY id",
            "CREATE TABLE <database>.copied (id UInt8) ENGINE = MergeTree ORDER BY id COMMENT 'from <database>'",
            // Two parts with the same row: the insert of the copy keeps one of them
            """
                    CREATE TABLE <database>.copied (id UInt8) ENGINE = ReplacingMergeTree ORDER BY id
                    -- next statement
                    SYSTEM STOP MERGES <database>.copied
                    -- next statement
                    INSERT INTO <database>.copied VALUES (1)
                    -- next statement
                    INSERT INTO <database>.copied VALUES (1)"""})
    void copyThatDiffersFromItsSourceIsRejected(String source) {
        String copy = "%s_copy".formatted(DATABASE_NAME);
        execute(shared, withDatabase("DROP DATABASE IF EXISTS <database> SYNC"),
                withDatabase("CREATE DATABASE <database>"));
        execute(shared, withDatabase(source).split("-- next statement"));
        try {
            assertThatThrownBy(() -> ClickHouseSchemaSnapshot.copyDatabase(shared, DATABASE_NAME, copy))
                    .hasMessageContaining("ClickHouse database copy differs from its source")
                    .hasMessageContaining("copied");
        } finally {
            execute(shared, TemplateUtils.newST("DROP DATABASE IF EXISTS <copy> SYNC").add("copy", copy).render(),
                    withDatabase("DROP DATABASE IF EXISTS <database> SYNC"));
        }
    }

    @Test
    void keyFollowsTheImageTheEnvironmentAndTheContentOfEachConfigFile(@TempDir Path directory) throws Exception {
        Path config = Files.writeString(directory.resolve("config.xml"), "<clickhouse/>");
        String key = ClickHouseSchemaSnapshot.key(withConfig(ClickHouseContainerUtils.newClickHouseContainer(false),
                config));

        assertThat(ClickHouseSchemaSnapshot.key(withConfig(ClickHouseContainerUtils.newClickHouseContainer(false),
                config))).isEqualTo(key);
        // Same file, new content: the real servers copy fixed paths, so only the content can tell them apart
        Files.writeString(config, "<clickhouse><timezone>UTC</timezone></clickhouse>");
        String editedConfigKey = ClickHouseSchemaSnapshot.key(
                withConfig(ClickHouseContainerUtils.newClickHouseContainer(false), config));
        Files.writeString(config, "<clickhouse/>");
        assertThat(List.of(
                editedConfigKey,
                ClickHouseSchemaSnapshot.key(withConfig(ClickHouseContainerUtils.newClickHouseContainer(false),
                        config).withEnv("TZ", "UTC")),
                // No pull: the key only needs the image name
                ClickHouseSchemaSnapshot.key(withConfig(new ClickHouseContainer(
                        DockerImageName.parse("clickhouse/clickhouse-server:26.3.62.3"))
                        .withImagePullPolicy(name -> false), config))))
                .doesNotContain(key)
                .doesNotHaveDuplicates();
    }

    // The database of this test JVM
    private static String withDatabase(String template) {
        return TemplateUtils.newST(template).add("database", DATABASE_NAME).render();
    }

    private static ClickHouseContainer withConfig(ClickHouseContainer server, Path config) {
        return server.withCopyFileToContainer(MountableFile.forHostPath(config),
                "/etc/clickhouse-server/config.d/extra.xml");
    }

    private ClickHouseContainer newServer() {
        var network = Network.newNetwork();
        var zookeeper = ClickHouseContainerUtils.newZookeeperContainer(false, network);
        var server = ClickHouseContainerUtils.newClickHouseContainer(false, network, zookeeper);
        containers.add(zookeeper);
        containers.add(server);
        return server;
    }

    private static List<String> describe(ClickHouseContainer server) throws SQLException {
        List<String> description = new ArrayList<>();
        List<String> databases = ClickHouseSchemaSnapshot.databases(server);
        for (String query : SCHEMA_QUERIES) {
            description.addAll(query(server, TemplateUtils.newST(query).add("databases", databases).render()));
        }
        for (String table : query(server, TemplateUtils.newST("""
                SELECT concat('`', database, '`.`', name, '`') FROM system.tables
                WHERE database IN (<databases:{database | '<database>'}; separator=", ">)
                AND NOT startsWith(name, '.inner')
                ORDER BY database, name""").add("databases", databases).render())) {
            description.add(table);
            description.addAll(query(server,
                    TemplateUtils.newST("SELECT * FROM <table> ORDER BY ALL").add("table", table).render()));
        }
        return description;
    }

    private static List<String> query(ClickHouseContainer server, String query) throws SQLException {
        try (var connection = server.createConnection("");
                var statement = connection.createStatement();
                var resultSet = statement.executeQuery(query)) {
            int columns = resultSet.getMetaData().getColumnCount();
            List<String> rows = new ArrayList<>();
            while (resultSet.next()) {
                List<String> values = new ArrayList<>();
                for (int column = 1; column <= columns; column++) {
                    values.add(resultSet.getString(column));
                }
                rows.add(String.join("\t", values));
            }
            return rows;
        }
    }

    private static void execute(ClickHouseContainer server, String... statements) {
        try (var connection = server.createConnection("");
                var statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
