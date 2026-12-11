package com.comet.opik.api.resources.utils;

import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.RandomStringUtils;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.MountableFile;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;

/**
 * Gives a test class empty, fully migrated databases of its own, in seconds, on servers the whole JVM shares.
 * <p>
 * Each schema variant gets one ClickHouse server per JVM, migrated once into {@code opik}, which then serves only as
 * the template: a class gets a clone, {@code opik_<random>}, with the same tables, materialized views and
 * replication paths. MySQL works the same way from {@code opik_template}, and its clone also copies the rows the
 * migrations seed. A class that used to start its own containers to get clean databases gets the same isolation
 * without starting a server or running a changelog.
 * <p>
 * Surefire runs the classes of a JVM one after another, and each class takes its clones when it starts. So a new clone
 * drops the clones of the classes before it: a server never holds more than one class's tables, whose replication
 * work would otherwise pile up on it and on ZooKeeper.
 */
@UtilityClass
public class ClonedDatabases {

    public enum ClickHouseSchema {
        /** The full changelog, as every other suite runs it. */
        MIGRATED(MigrationUtils::runClickhouseDbMigration),
        /** The changelog with the runbook's traces cutover and Distributed wrap spliced in. */
        POST_CUTOVER_TRACES(PostCutoverTraces::migrate);

        private final Consumer<ClickHouseContainer> migration;

        ClickHouseSchema(Consumer<ClickHouseContainer> migration) {
            this.migration = migration;
        }
    }

    public record ClickHouseClone(@NonNull ClickHouseContainer container, @NonNull String database) {

        public DatabaseAnalyticsFactory analyticsFactory() {
            return ClickHouseContainerUtils.newDatabaseAnalyticsFactory(container, database);
        }
    }

    /** Some classes read system logs, which this flushes within a second. Classes filter them by their own ids. */
    private static final String FAST_LOG_FLUSH_CONFIG = "clickhouse-fast-log-flush.xml";
    private static final String MYSQL_TEMPLATE = "opik_template";
    private static final int CLONE_SUFFIX_LENGTH = 12;
    private static final int LEFTOVER_CLONE_MIN_AGE_MINUTES = 60;
    private static final String MYSQL_ADMIN = "root";
    private static final Pattern QUALIFIED_TEMPLATE = Pattern
            .compile("(?<![\\w.`])`?" + DATABASE_NAME + "`?\\.");
    private static final Map<ClickHouseSchema, ClickHouseContainer> CLICKHOUSE_SERVERS = new EnumMap<>(
            ClickHouseSchema.class);
    private static final List<String> MIGRATED_MYSQL_TEMPLATES = new ArrayList<>();
    private static final List<ClickHouseClone> LIVE_CLICKHOUSE_CLONES = new ArrayList<>();
    private static final Map<String, List<String>> LIVE_MYSQL_CLONES = new HashMap<>();

    public static synchronized ClickHouseClone newClickHouseDatabase(@NonNull ClickHouseSchema schema) {
        dropClickHouseClones();
        var server = clickHouseServer(schema);
        var clone = newDatabaseName();
        try (var connection = server.createConnection(""); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE %s".formatted(clone));
            for (var ddl : templateClickHouseDdl(connection)) {
                statement.execute(rewriteClickHouseDdl(ddl, clone));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("Failed to clone ClickHouse database '%s'".formatted(clone), exception);
        }
        var created = new ClickHouseClone(server, clone);
        LIVE_CLICKHOUSE_CLONES.add(created);
        return created;
    }

    /** Returns a JDBC URL for a new copy of the migrated MySQL schema and its seed rows, for the container's user. */
    public static synchronized String newMySqlDatabase(@NonNull MySQLContainer mysql) {
        migrateMySqlTemplate(mysql);
        var clone = newDatabaseName();
        var live = LIVE_MYSQL_CLONES.computeIfAbsent(mysql.getContainerId(), key -> new ArrayList<>());
        try (var connection = adminConnection(mysql); var statement = connection.createStatement()) {
            for (var previous : live) {
                statement.execute("DROP DATABASE IF EXISTS `%s`".formatted(previous));
            }
            live.clear();
            statement.execute("CREATE DATABASE `%s`".formatted(clone));
            live.add(clone);
            statement.execute("USE `%s`".formatted(clone));
            statement.execute("SET FOREIGN_KEY_CHECKS = 0");
            for (var table : mySqlTemplateTables(connection)) {
                statement.execute(showCreateTable(connection, table));
                var columns = storedColumns(connection, table);
                statement.execute("INSERT INTO `%s`.`%s` (%s) SELECT %s FROM `%s`.`%s`"
                        .formatted(clone, table, columns, columns, MYSQL_TEMPLATE, table));
            }
            statement.execute("GRANT ALL PRIVILEGES ON `%s`.* TO '%s'@'%%'".formatted(clone, mysql.getUsername()));
        } catch (SQLException exception) {
            throw new IllegalStateException("Failed to clone MySQL database '%s'".formatted(clone), exception);
        }
        return withDatabase(mysql.getJdbcUrl(), mysql.getDatabaseName(), clone);
    }

    private static void dropClickHouseClones() {
        for (var clone : LIVE_CLICKHOUSE_CLONES) {
            try (var connection = clone.container().createConnection("");
                    var statement = connection.createStatement()) {
                statement.execute("DROP DATABASE IF EXISTS %s SYNC".formatted(clone.database()));
            } catch (SQLException exception) {
                throw new IllegalStateException("Failed to drop ClickHouse clone '%s'".formatted(clone.database()),
                        exception);
            }
        }
        LIVE_CLICKHOUSE_CLONES.clear();
    }

    private static synchronized ClickHouseContainer clickHouseServer(ClickHouseSchema schema) {
        return CLICKHOUSE_SERVERS.computeIfAbsent(schema, key -> {
            var network = Network.newNetwork();
            var zookeeper = ClickHouseContainerUtils.newZookeeperContainer(false, network);
            var clickHouse = ClickHouseContainerUtils.newClickHouseContainer(false, network, zookeeper)
                    .withCopyFileToContainer(MountableFile.forClasspathResource(FAST_LOG_FLUSH_CONFIG),
                            "/etc/clickhouse-server/config.d/" + FAST_LOG_FLUSH_CONFIG);
            Startables.deepStart(zookeeper, clickHouse).join();
            key.migration.accept(clickHouse);
            return clickHouse;
        });
    }

    private static List<String> templateClickHouseDdl(Connection connection) throws SQLException {
        // Materialized views last: one that writes TO a table needs that table to exist.
        var query = """
                SELECT create_table_query FROM system.tables
                WHERE database = '%s' AND NOT startsWith(name, '.inner')
                ORDER BY engine IN ('MaterializedView', 'View'), name
                """.formatted(DATABASE_NAME);
        var ddl = new ArrayList<String>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(query)) {
            while (rows.next()) {
                ddl.add(rows.getString(1));
            }
        }
        return ddl;
    }

    static String rewriteClickHouseDdl(String ddl, String clone) {
        return QUALIFIED_TEMPLATE.matcher(ddl).replaceAll(Matcher.quoteReplacement(clone + "."))
                .replace("/" + DATABASE_NAME + "/", "/" + clone + "/")
                .replace("'" + DATABASE_NAME + "'", "'" + clone + "'");
    }

    private static synchronized void migrateMySqlTemplate(MySQLContainer mysql) {
        var key = mysql.getContainerId();
        if (MIGRATED_MYSQL_TEMPLATES.contains(key)) {
            return;
        }
        try (var connection = adminConnection(mysql); var statement = connection.createStatement()) {
            // A reused container keeps the last clone of every earlier JVM. A clone in use is younger than an hour:
            // another JVM on the same container may be running a class on it.
            for (var leftover : leftoverMySqlClones(connection)) {
                statement.execute("DROP DATABASE IF EXISTS `%s`".formatted(leftover));
            }
            statement.execute("CREATE DATABASE IF NOT EXISTS `%s`".formatted(MYSQL_TEMPLATE));
        } catch (SQLException exception) {
            throw new IllegalStateException("Failed to create the MySQL template", exception);
        }
        var templateUrl = withDatabase(mysql.getJdbcUrl(), mysql.getDatabaseName(), MYSQL_TEMPLATE);
        try (var connection = DriverManager.getConnection(templateUrl, MYSQL_ADMIN, mysql.getPassword())) {
            MigrationUtils.runMysqlDbMigration(connection, MYSQL_TEMPLATE);
        } catch (SQLException exception) {
            throw new IllegalStateException("Failed to migrate the MySQL template", exception);
        }
        MIGRATED_MYSQL_TEMPLATES.add(key);
    }

    private static List<String> leftoverMySqlClones(Connection connection) throws SQLException {
        var clones = new ArrayList<String>();
        try (var statement = connection.prepareStatement("""
                SELECT table_schema FROM information_schema.tables
                WHERE table_schema REGEXP ?
                GROUP BY table_schema
                HAVING MAX(create_time) < NOW() - INTERVAL ? MINUTE
                """)) {
            statement.setString(1, "^%s_[a-z0-9]{%d}$".formatted(DATABASE_NAME, CLONE_SUFFIX_LENGTH));
            statement.setInt(2, LEFTOVER_CLONE_MIN_AGE_MINUTES);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    clones.add(rows.getString(1));
                }
            }
        }
        return clones;
    }

    private static List<String> mySqlTemplateTables(Connection connection) throws SQLException {
        var tables = new ArrayList<String>();
        try (var statement = connection.prepareStatement("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = ? AND table_type = 'BASE TABLE'
                """)) {
            statement.setString(1, MYSQL_TEMPLATE);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    tables.add(rows.getString(1));
                }
            }
        }
        return tables;
    }

    /** The columns an insert may set: a generated column refuses any value, even the one it computed. */
    private static String storedColumns(Connection connection, String table) throws SQLException {
        var columns = new ArrayList<String>();
        try (var statement = connection.prepareStatement("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = ? AND table_name = ? AND extra NOT LIKE '%GENERATED%'
                ORDER BY ordinal_position
                """)) {
            statement.setString(1, MYSQL_TEMPLATE);
            statement.setString(2, table);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    columns.add("`" + rows.getString(1) + "`");
                }
            }
        }
        return String.join(", ", columns);
    }

    private static String showCreateTable(Connection connection, String table) throws SQLException {
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("SHOW CREATE TABLE `%s`.`%s`".formatted(MYSQL_TEMPLATE, table))) {
            rows.next();
            return rows.getString(2);
        }
    }

    private static Connection adminConnection(MySQLContainer mysql) throws SQLException {
        return DriverManager.getConnection(mysql.getJdbcUrl(), MYSQL_ADMIN, mysql.getPassword());
    }

    private static String withDatabase(String jdbcUrl, String from, String to) {
        return jdbcUrl.replaceFirst("/" + Pattern.quote(from) + "(\\?|$)", Matcher.quoteReplacement("/" + to) + "$1");
    }

    private static String newDatabaseName() {
        return "%s_%s".formatted(DATABASE_NAME,
                RandomStringUtils.secure().nextAlphanumeric(CLONE_SUFFIX_LENGTH).toLowerCase(Locale.ROOT));
    }
}
