package com.comet.opik.api.resources.utils;

import com.comet.opik.utils.template.TemplateUtils;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;

public class MySQLContainerUtils {

    public static MySQLContainer newMySQLContainer() {
        return newMySQLContainer(true);
    }

    /**
     * Creates a new MySQL test container.
     * <p>
     * Keeps {@link java.time.Instant} reads independent of the JVM default timezone: {@code connectionTimeZone}
     * replaces the deprecated {@code serverTimezone} alias, and {@code forceConnectionTimeZoneToSession} pins the
     * session {@code time_zone} to UTC.
     */
    public static MySQLContainer newMySQLContainer(boolean reusable) {
        var container = new ForkAwareMySQLContainer(DockerImageName.parse("mysql:8.4.2"));
        if (reusable && ForkDatabases.ENABLED) {
            // The connection pools of the apps of every test JVM, on one server: its default is 151
            container.withCommand("--max-connections=500");
        }
        return container
                .withUrlParam("createDatabaseIfNotExist", "true")
                .withUrlParam("rewriteBatchedStatements", "true")
                .withUrlParam("connectionTimeZone", "UTC")
                .withUrlParam("forceConnectionTimeZoneToSession", "true")
                .withDatabaseName(ForkDatabases.BASE_NAME)
                .withPassword("opik")
                .withUsername("opik")
                .withReuse(reusable);
    }

    public static Map<String, String> migrationParameters() {
        return migrationParameters(ForkDatabases.BASE_NAME);
    }

    static Map<String, String> migrationParameters(String databaseName) {
        return Map.of("STATE_DB_DATABASE_NAME", databaseName);
    }

    /**
     * With a database for each fork, a reusable server is shared by the test JVMs: it is found or started under their
     * lock, never stopped, and once started it hands out the database of this JVM in place of the one it was created
     * with. The server is still created with the same database name in every JVM, or they would not find it for reuse.
     */
    private static class ForkAwareMySQLContainer extends MySQLContainer {

        private volatile boolean forkDatabaseCreated;

        ForkAwareMySQLContainer(DockerImageName image) {
            super(image);
        }

        @Override
        protected void doStart() {
            ForkDatabases.startLockedIfShared(this, () -> {
                super.doStart();
                if (ForkDatabases.isSharedByForks(this)) {
                    createForkDatabase();
                    forkDatabaseCreated = true;
                }
            });
        }

        /** The user of the tests only has rights on the database the server was created with. */
        private void createForkDatabase() {
            String url = "jdbc:mysql://%s:%d/".formatted(getHost(), getMappedPort(MYSQL_PORT));
            try (var connection = DriverManager.getConnection(url, "root", getPassword());
                    var statement = connection.createStatement()) {
                statement.execute(TemplateUtils.newST("CREATE DATABASE IF NOT EXISTS `<database>`")
                        .add("database", ForkDatabases.databaseName())
                        .render());
                statement.execute(TemplateUtils.newST("GRANT ALL PRIVILEGES ON `<database>`.* TO '<user>'@'%'")
                        .add("database", ForkDatabases.databaseName())
                        .add("user", getUsername())
                        .render());
            } catch (SQLException exception) {
                throw new IllegalStateException(
                        "Could not create the MySQL database '%s'".formatted(ForkDatabases.databaseName()), exception);
            }
        }

        @Override
        public String getDatabaseName() {
            return forkDatabaseCreated ? ForkDatabases.databaseName() : super.getDatabaseName();
        }

        @Override
        public String getJdbcUrl() {
            String url = super.getJdbcUrl();
            if (!forkDatabaseCreated) {
                return url;
            }
            String forkUrl = url.replaceFirst("/%s\\?".formatted(ForkDatabases.BASE_NAME),
                    "/%s?".formatted(ForkDatabases.databaseName()));
            // The URL is built by Testcontainers: if its form changes, the JVMs must not quietly share one database
            if (forkUrl.equals(url)) {
                throw new IllegalStateException("No database '%s' to replace in the MySQL URL '%s'"
                        .formatted(ForkDatabases.BASE_NAME, url));
            }
            return forkUrl;
        }

        @Override
        public void stop() {
            ForkDatabases.stopUnlessShared(this, super::stop);
        }
    }
}
