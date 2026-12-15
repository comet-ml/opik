package com.comet.opik.db;

import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClickHouseSchemaSnapshot;
import com.comet.opik.api.resources.utils.MigrationUtils;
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

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * A server that gets the saved schema must hold what a server that replayed the changelog holds: every table and view
 * as the server defines it, and the rows the migrations left, the Liquibase changelog tables included, so Liquibase
 * finds nothing to apply on it.
 * <p>
 * Each server has its own network and ZooKeeper: two servers on one ZooKeeper would share replica paths.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClickHouseSchemaSnapshotTest {

    private static final String DATABASES = "('default', '%s')".formatted(DATABASE_NAME);

    /**
     * The definition of every table and view (columns, codecs, keys, TTL, indices and projections are part of it), and
     * what a migration could create outside the saved databases: another database, a function.
     */
    private static final List<String> SCHEMA_QUERIES = List.of("""
            SELECT database, name, engine, engine_full, create_table_query, as_select, comment
            FROM system.tables WHERE database IN %s AND NOT startsWith(name, '.inner') ORDER BY database, name
            """.formatted(DATABASES), """
            SELECT name, engine FROM system.databases
            WHERE name NOT IN ('system', 'INFORMATION_SCHEMA', 'information_schema') ORDER BY name
            """, """
            SELECT name, create_query FROM system.functions WHERE origin = 'SQLUserDefined' ORDER BY name
            """);

    private final List<GenericContainer<?>> containers = new ArrayList<>();
    private final ClickHouseContainer replayed = newServer();
    private final ClickHouseContainer restored = newServer();
    private final ClickHouseContainer emptied = newServer();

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
                    CREATE DATABASE %1$s
                    -- next statement
                    CREATE TABLE %1$s.replayed (id UInt8)
                    ENGINE = ReplicatedMergeTree('/clickhouse/tables/{shard}/%1$s/replayed', '{replica}') ORDER BY id
                    -- next statement
                    CREATE TABLE default.left_by_the_snapshot (id UInt8) ENGINE = MergeTree ORDER BY id"""})
    void badSnapshotIsDeletedAndTheServerEmptiedBeforeTheReplay(String badSnapshot, @TempDir Path directory)
            throws Exception {
        execute(emptied, "DROP DATABASE IF EXISTS %s SYNC".formatted(DATABASE_NAME),
                "DROP TABLE IF EXISTS default.DATABASECHANGELOGLOCK SYNC");
        // The database of this test JVM, which differs between JVMs
        Path snapshot = Files.writeString(directory.resolve("snapshot.sql"), badSnapshot.formatted(DATABASE_NAME));

        // A short changelog stands in for the real one, whose replay the test above covers. The table is replicated
        // as the real ones are: the replay only works if emptying the server also removed its replica from ZooKeeper
        ClickHouseSchemaSnapshot.migrate(emptied, snapshot, () -> execute(emptied,
                "CREATE DATABASE %s".formatted(DATABASE_NAME),
                """
                        CREATE TABLE %1$s.replayed (id UInt8)
                        ENGINE = ReplicatedMergeTree('/clickhouse/tables/{shard}/%1$s/replayed', '{replica}')
                        ORDER BY id
                        """.formatted(DATABASE_NAME),
                "CREATE TABLE default.DATABASECHANGELOGLOCK (ID Int64, LOCKED UInt8) ENGINE = MergeTree ORDER BY ID"));

        assertThat(query(emptied, "SELECT database, name FROM system.tables WHERE database IN %s ORDER BY ALL"
                .formatted(DATABASES)))
                .containsExactly("default\tDATABASECHANGELOGLOCK", "%s\treplayed".formatted(DATABASE_NAME));
        assertThat(Files.readString(snapshot)).contains("replayed").doesNotContain("left_by_the_snapshot");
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
        for (String query : SCHEMA_QUERIES) {
            description.addAll(query(server, query));
        }
        for (String table : query(server, """
                SELECT concat('`', database, '`.`', name, '`') FROM system.tables
                WHERE database IN %s AND NOT startsWith(name, '.inner')
                ORDER BY database, name""".formatted(DATABASES))) {
            description.add(table);
            description.addAll(query(server, "SELECT * FROM %s ORDER BY ALL".formatted(table)));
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
