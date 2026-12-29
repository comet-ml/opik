package com.comet.opik.api.resources.utils;

import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.template.TemplateUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.hash.Hasher;
import com.google.common.hash.Hashing;
import com.google.common.io.Resources;
import liquibase.Liquibase;
import liquibase.ext.clickhouse.database.ClickHouseDatabase;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.core.ConditionTimeoutException;
import org.testcontainers.clickhouse.ClickHouseContainer;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.awaitility.Awaitility.await;

/**
 * Saves the schema a test ClickHouse server holds after the first replay of the changelog, and loads it into later
 * empty servers, which then skip the replay.
 * <p>
 * The file holds the database, every table and view, and the rows the migrations left, the Liquibase changelog tables
 * included: after a load, Liquibase finds nothing to apply. Its name holds {@link #key}, so a changed
 * migration, parameter, image or server config gives a new file and a real replay. When a file does not work, the
 * server is emptied, the changelog replays and the file saved after it replaces the old one.
 * <p>
 * Test JVMs can share the directory: a save renames a whole file into place. One thread of one JVM at a time migrates
 * each server, under a lock named after its address, so two runs on one reused server do not both load the schema, and
 * different servers do not wait on each other. A server that is not empty always replays, and so does every server with
 * {@code -Dopik.test.schemaSnapshot=false}. {@code -Dopik.test.schemaSnapshotDir} sets the directory, by default
 * {@code opik-test-clickhouse-schema} under {@code java.io.tmpdir}.
 */
@Slf4j
@UtilityClass
public class ClickHouseSchemaSnapshot {

    /**
     * Bump when what {@link #save} writes, how {@link #restore} reads it, or how {@link MigrationUtils} runs the
     * changelog changes: older files are then ignored.
     */
    private static final String FORMAT_VERSION = "1";

    private static final boolean ENABLED = Boolean
            .parseBoolean(System.getProperty("opik.test.schemaSnapshot", "true"));
    private static final Path DIRECTORY = Path.of(System.getProperty("opik.test.schemaSnapshotDir",
            Path.of(System.getProperty("java.io.tmpdir"), "opik-test-clickhouse-schema").toString()));

    private static final String SEPARATOR = "\n-- next statement\n";
    /** Created after the tables they read from or write to, and after those tables got their rows. */
    private static final Set<String> LATE_ENGINES = Set.of("Distributed", "Dictionary", "View", "MaterializedView");
    /**
     * A stalled server fails the setup in under two minutes, not at the CI job timeout. A statement waits as long as on
     * the Liquibase JDBC path; no statement of a saved schema comes near it.
     */
    private static final Duration STATEMENT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration CANCEL_TIMEOUT = Duration.ofSeconds(10);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    /** Outside the snapshot directory: runs with different directories can still share a reused server. */
    private static final Path LOCK_DIRECTORY = Path.of(System.getProperty("java.io.tmpdir"),
            "opik-test-clickhouse-locks");
    /** A run stopped while it holds the lock (a breakpoint, a suspended process) fails the others, not hangs them. */
    static final Duration LOCK_WAIT = Duration.ofMinutes(5);
    private static final ConcurrentMap<String, Object> SERVER_MONITORS = new ConcurrentHashMap<>();

    /** Runs {@code changelog} on the server. An empty server first gets the saved schema, when there is one. */
    static void migrate(ClickHouseContainer container, Runnable changelog) {
        if (ENABLED) {
            migrate(container, DIRECTORY.resolve("opik-test-clickhouse-schema-%s.sql".formatted(key(container))),
                    changelog);
        } else {
            changelog.run();
        }
    }

    /**
     * {@link #migrate(ClickHouseContainer, Runnable)} with the snapshot in {@code file}, holding the lock of the server
     * against the other threads and JVMs. When the lock file cannot be created, the changelog runs and no snapshot is
     * read or saved; when another run holds the lock for longer than {@link #LOCK_WAIT}, the setup fails.
     */
    public static void migrate(ClickHouseContainer container, Path file, Runnable changelog) {
        String server = "%s-%d".formatted(container.getHost(), container.getMappedPort(8123));
        synchronized (SERVER_MONITORS.computeIfAbsent(server, name -> new Object())) {
            try (FileChannel lock = lock(LOCK_DIRECTORY.resolve("opik-test-clickhouse-%s.lock".formatted(server)))) {
                if (lock != null && isEmpty(container)) {
                    migrateEmpty(container, file, changelog);
                } else {
                    changelog.run();
                }
            } catch (IOException exception) {
                log.warn("Could not release the ClickHouse server lock, server '{}'", server, exception);
            }
        }
    }

    /**
     * Null when the lock file cannot be created or locked. Throws when another run holds the lock for longer than
     * {@link #LOCK_WAIT}. Closing the channel releases the lock.
     */
    private static FileChannel lock(Path lockFile) {
        FileChannel channel;
        try {
            Files.createDirectories(lockFile.getParent());
            channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        } catch (IOException exception) {
            log.warn("Could not create the ClickHouse server lock, migrating without the saved schema, file '{}'",
                    lockFile, exception);
            return null;
        }
        try {
            // Same thread: an interrupt during tryLock would close the channel
            await().atMost(LOCK_WAIT).pollInSameThread().pollInterval(Duration.ofMillis(200))
                    .until(() -> tryLock(channel));
            return channel;
        } catch (ConditionTimeoutException exception) {
            close(channel);
            throw new IllegalStateException(
                    "Another run held the ClickHouse server lock too long, wait '%s', file '%s'"
                            .formatted(LOCK_WAIT, lockFile),
                    exception);
        } catch (UncheckedIOException exception) {
            close(channel);
            log.warn("Could not lock the ClickHouse server, migrating without the saved schema, file '{}'", lockFile,
                    exception);
            return null;
        } catch (RuntimeException exception) {
            close(channel);
            throw exception;
        }
    }

    static boolean tryLock(FileChannel channel) {
        try {
            return channel.tryLock() != null;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static void close(FileChannel channel) {
        try {
            channel.close();
        } catch (IOException exception) {
            log.warn("Could not close the ClickHouse server lock", exception);
        }
    }

    private static void migrateEmpty(ClickHouseContainer container, Path file, Runnable changelog) {
        if (restore(container, file)) {
            try {
                // Liquibase checks the restored ledger and finds nothing to apply
                changelog.run();
                return;
            } catch (RuntimeException exception) {
                log.warn("The ClickHouse changelog failed on the restored schema, replaying it, file '{}'", file,
                        exception);
                emptyServer(container);
            }
        }
        changelog.run();
        save(container, file);
    }

    /**
     * What shapes the schema the changelog builds on this server: the changelog and every migration file, the Liquibase
     * parameters and versions, the server image, its environment and the files copied into it (the server config). No
     * test server is shaped in another way.
     */
    public static String key(ClickHouseContainer container) {
        Hasher hasher = Hashing.sha256().newHasher();
        putText(hasher, FORMAT_VERSION);
        putText(hasher, String.valueOf(new TreeMap<>(ClickHouseContainerUtils
                .migrationParameters(ClickHouseContainerUtils.changelogDatabaseName(container)))));
        // The jar names carry the versions of Liquibase and of its ClickHouse extension, which write the ledger
        putText(hasher, jarName(Liquibase.class));
        putText(hasher, jarName(ClickHouseDatabase.class));
        putTree(hasher, changelogDirectory());
        putText(hasher, container.getDockerImageName());
        putText(hasher, String.valueOf(new TreeMap<>(container.getEnvMap())));
        container.getCopyToFileContainerPathMap().entrySet().stream()
                .sorted(Map.Entry.comparingByValue())
                .forEach(copy -> {
                    putText(hasher, copy.getValue());
                    putTree(hasher, Path.of(copy.getKey().getResolvedPath()));
                });
        return hasher.hash().toString().substring(0, 16);
    }

    /**
     * Loads the saved schema into an empty server. False when there is none, or when it did not load. The file stays:
     * a load can fail for reasons outside it, and a bad file is replaced by the save after the replay.
     */
    public static boolean restore(ClickHouseContainer container, Path file) {
        if (!Files.exists(file)) {
            return false;
        }
        try {
            for (String statement : Files.readString(file).split(SEPARATOR)) {
                run(container, statement);
            }
            log.info("Restored the ClickHouse schema, file '{}'", file);
            return true;
        } catch (IOException | RuntimeException exception) {
            log.warn("Could not load the saved ClickHouse schema, replaying the changelog, file '{}'", file,
                    exception);
            emptyServer(container);
            return false;
        }
    }

    /** Drops what the saved schema created, so the changelog replays on an empty server. */
    private static void emptyServer(ClickHouseContainer container) {
        run(container, TemplateUtils.newST("DROP DATABASE IF EXISTS `<database>` SYNC")
                .add("database", ClickHouseContainerUtils.changelogDatabaseName(container)).render());
        for (JsonNode table : jsonRows(container, """
                SELECT name FROM system.tables WHERE database = 'default'
                FORMAT JSONEachRow""")) {
            run(container, TemplateUtils.newST("DROP TABLE IF EXISTS `default`.`<table>` SYNC")
                    .add("table", table.get("name").asText()).render());
        }
        if (!isEmpty(container)) {
            throw new IllegalStateException(
                    "Could not empty the ClickHouse server after a failed schema load. Remove the container.");
        }
    }

    /** Saves what the changelog built on an empty server. */
    private static void save(ClickHouseContainer container, Path file) {
        try {
            // Liquibase releases its lock with an asynchronous mutation: a dump taken before it ends would save a
            // locked ledger
            await().atMost(Duration.ofSeconds(30)).until(() -> "0".equals(run(container,
                    "SELECT count() FROM default.DATABASECHANGELOGLOCK WHERE LOCKED").strip()));
            String snapshot = String.join(SEPARATOR, dump(container));
            Files.createDirectories(file.getParent());
            // Renamed into place, so another JVM reads a whole file or none. Not named *.sql before that
            Path temporary = Files.createTempFile(file.getParent(), file.getFileName() + ".", ".tmp");
            Files.writeString(temporary, snapshot);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
            log.info("Saved the ClickHouse schema, file '{}'", file);
        } catch (IOException | RuntimeException exception) {
            // Only a lost speed-up: the next empty server replays and tries again
            log.warn("Could not save the ClickHouse schema, file '{}'", file, exception);
        }
    }

    /** The database, then the tables, their rows, and last what reads from them. */
    private static List<String> dump(ClickHouseContainer container) {
        List<String> tables = new ArrayList<>();
        List<String> rows = new ArrayList<>();
        List<String> late = new ArrayList<>();
        tables.add(run(container, TemplateUtils.newST("SHOW CREATE DATABASE `<database>` FORMAT TabSeparatedRaw")
                .add("database", ClickHouseContainerUtils.changelogDatabaseName(container)).render())
                .strip()
                .replaceFirst("^CREATE DATABASE", "CREATE DATABASE IF NOT EXISTS"));
        // An inner table of a materialized view is created again with its view
        for (JsonNode table : jsonRows(container, TemplateUtils.newST("""
                SELECT database, name, engine, create_table_query FROM system.tables
                WHERE database IN (<databases:{database | '<database>'}; separator=", ">)
                AND NOT startsWith(name, '.inner')
                ORDER BY database, name
                FORMAT JSONEachRow""").add("databases", databases(container)).render())) {
            String createQuery = table.get("create_table_query").asText();
            if (LATE_ENGINES.contains(table.get("engine").asText())) {
                late.add(createQuery);
                continue;
            }
            tables.add(createQuery);
            String database = table.get("database").asText();
            String name = table.get("name").asText();
            String data = run(container, TemplateUtils.newST("SELECT * FROM `<database>`.`<table>` FORMAT JSONEachRow")
                    .add("database", database).add("table", name).render());
            if (!data.isBlank()) {
                rows.add(TemplateUtils.newST("INSERT INTO `<database>`.`<table>` FORMAT JSONEachRow\n<rows>")
                        .add("database", database).add("table", name).add("rows", data.strip()).render());
            }
        }
        return Stream.of(tables, rows, late).flatMap(List::stream).toList();
    }

    private static boolean isEmpty(ClickHouseContainer container) {
        return "0".equals(run(container, TemplateUtils.newST("""
                SELECT count() FROM system.tables
                WHERE database IN (<databases:{database | '<database>'}; separator=", ">)""")
                .add("databases", databases(container)).render()).strip());
    }

    /** The database of the Liquibase ledger and the one the changelog builds. */
    public static List<String> databases(ClickHouseContainer container) {
        return List.of("default", ClickHouseContainerUtils.changelogDatabaseName(container));
    }

    /**
     * Gives {@code target} the tables, views and rows of {@code source}, which the changelog built on the same server,
     * in place of what it held: on a server reused from an earlier run that is the data of the earlier tests, and the
     * schema and rows of an older changelog. The Liquibase ledger stays one for the server.
     * <p>
     * Every statement is the one ClickHouse holds for the source table with the database name replaced, so the
     * replicated tables of the copy get their own ZooKeeper paths. A database name that is also a word of a column
     * default or a comment would be replaced there too, so {@link #differences} compares the copy with its source at
     * the end: the columns, the engines, the view queries, the comments and the row counts.
     */
    public static void copyDatabase(ClickHouseContainer container, String source, String target) {
        run(container, TemplateUtils.newST("DROP DATABASE IF EXISTS `<target>` SYNC").add("target", target).render());
        Pattern sourceName = Pattern.compile("(?<![A-Za-z0-9_])%s(?![A-Za-z0-9_])".formatted(Pattern.quote(source)));
        List<String> tables = new ArrayList<>();
        List<String> rows = new ArrayList<>();
        List<String> late = new ArrayList<>();
        tables.add(run(container, TemplateUtils.newST("SHOW CREATE DATABASE `<source>` FORMAT TabSeparatedRaw")
                .add("source", source).render()).strip());
        for (JsonNode table : jsonRows(container, TemplateUtils.newST("""
                SELECT name, engine, create_table_query, total_rows FROM system.tables
                WHERE database = '<source>' AND NOT startsWith(name, '.inner')
                ORDER BY name
                FORMAT JSONEachRow""").add("source", source).render())) {
            String createQuery = sourceName.matcher(table.get("create_table_query").asText()).replaceAll(target);
            if (LATE_ENGINES.contains(table.get("engine").asText())) {
                late.add(createQuery);
                continue;
            }
            tables.add(createQuery);
            if (table.path("total_rows").asLong(0) > 0) {
                rows.add(TemplateUtils.newST("INSERT INTO `<target>`.`<table>` SELECT * FROM `<source>`.`<table>`")
                        .add("target", target).add("source", source).add("table", table.get("name").asText())
                        .render());
            }
        }
        tables.set(0, sourceName.matcher(tables.getFirst()).replaceAll(target));
        Stream.of(tables, rows, late).flatMap(List::stream).forEach(statement -> run(container, statement));
        List<String> differences = differences(container, source, target);
        if (!differences.isEmpty()) {
            throw new IllegalStateException(
                    "ClickHouse database copy differs from its source, target '%s', source '%s', differences '%s'"
                            .formatted(target, source, differences));
        }
        log.info("Copied the ClickHouse database '{}' to '{}', tables '{}'", source, target,
                tables.size() + late.size() - 1);
    }

    /**
     * Tables and columns that {@code source} and {@code target} do not hold in the same way. Comments are compared as
     * they are: one that names the database must not change in the copy. The row counts are of the stored rows: a
     * migration that leaves rows a merge would remove makes the copy differ.
     */
    static List<String> differences(ClickHouseContainer container, String source, String target) {
        return run(container, TemplateUtils.newST("""
                SELECT line FROM (
                    SELECT line, countIf(side = 1) AS in_source, countIf(side = 2) AS in_target FROM (
                        SELECT line, side FROM (
                            SELECT concat(table, '.', name, ' ', type, ' ', default_kind, ' ', default_expression, ' ',
                                toString(is_in_partition_key), toString(is_in_sorting_key),
                                toString(is_in_primary_key), ' ', comment) AS line,
                                if(database = '<source>', 1, 2) AS side
                            FROM system.columns WHERE database IN ('<source>', '<target>')
                            UNION ALL
                            SELECT concat(name, ' ', engine, ' ', replaceAll(engine_full, database, '{database}'), ' ',
                                replaceAll(as_select, database, '{database}'), ' ', comment, ' ',
                                toString(ifNull(total_rows, 0))) AS line,
                                if(database = '<source>', 1, 2) AS side
                            FROM system.tables
                            WHERE database IN ('<source>', '<target>') AND NOT startsWith(name, '.inner')
                        )
                    ) GROUP BY line HAVING in_source != in_target
                ) ORDER BY line FORMAT TabSeparatedRaw""").add("source", source).add("target", target).render())
                .lines()
                .filter(line -> !line.isBlank())
                .toList();
    }

    private static List<JsonNode> jsonRows(ClickHouseContainer container, String query) {
        return run(container, query).lines()
                .filter(line -> !line.isBlank())
                .map(JsonUtils::getJsonNodeFromString)
                .toList();
    }

    private static String run(ClickHouseContainer container, String statement) {
        String queryId = UUID.randomUUID().toString();
        try {
            return send(container, statement, "query_id=%s".formatted(queryId), STATEMENT_TIMEOUT);
        } catch (UncheckedIOException exception) {
            if (exception.getCause() instanceof HttpTimeoutException
                    && !(exception.getCause() instanceof HttpConnectTimeoutException)) {
                cancel(container, queryId, exception);
            }
            throw exception;
        }
    }

    /** A statement that timed out keeps running on the server: stop it before anything else touches the tables. */
    private static void cancel(ClickHouseContainer container, String queryId, RuntimeException timeout) {
        try {
            send(container, "KILL QUERY WHERE query_id = {query_id:String} SYNC",
                    "param_query_id=%s".formatted(queryId), CANCEL_TIMEOUT);
        } catch (RuntimeException exception) {
            timeout.addSuppressed(exception);
        }
    }

    private static String send(ClickHouseContainer container, String statement, String parameters,
            Duration timeout) {
        // The timeout ends at the response headers: wait_end_of_query=1 holds them until the statement ends
        var request = HttpRequest
                .newBuilder(URI.create("http://%s:%d/?wait_end_of_query=1&%s"
                        .formatted(container.getHost(), container.getMappedPort(8123), parameters)))
                .header("X-ClickHouse-User", container.getUsername())
                .header("X-ClickHouse-Key", container.getPassword())
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(statement, StandardCharsets.UTF_8))
                .build();
        try {
            var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("ClickHouse refused a statement, status '%d', statement '%s', body '%s'"
                        .formatted(response.statusCode(), statement.lines().findFirst().orElse(""),
                                response.body().strip()));
            }
            return response.body();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private static void putText(Hasher hasher, String text) {
        putBytes(hasher, text.getBytes(StandardCharsets.UTF_8));
    }

    /** Length-prefixed, so two different lists of parts never hash the same input. */
    private static void putBytes(Hasher hasher, byte[] bytes) {
        hasher.putInt(bytes.length).putBytes(bytes);
    }

    /** A file, or every file under a directory: relative path and content. */
    private static void putTree(Hasher hasher, Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                putText(hasher, root.relativize(file).toString());
                putBytes(hasher, Files.readAllBytes(file));
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static String jarName(Class<?> type) {
        return new File(type.getProtectionDomain().getCodeSource().getLocation().getPath()).getName();
    }

    /** The folder of the changelog and of its migration files, on the test classpath. */
    private static Path changelogDirectory() {
        try {
            return Path.of(Resources.getResource(MigrationUtils.CLICKHOUSE_CHANGELOG_FILE).toURI()).getParent();
        } catch (URISyntaxException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
