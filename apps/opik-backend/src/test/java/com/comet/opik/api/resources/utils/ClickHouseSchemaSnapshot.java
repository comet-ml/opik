package com.comet.opik.api.resources.utils;

import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.base.Suppliers;
import com.google.common.hash.Hasher;
import com.google.common.hash.Hashing;
import liquibase.Liquibase;
import liquibase.ext.clickhouse.database.ClickHouseDatabase;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.testcontainers.clickhouse.ClickHouseContainer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The migrated ClickHouse schema of a test server, saved after the first replay of the changelog and loaded into later
 * empty servers instead of replaying the changelog again.
 * <p>
 * Many test classes start a server of their own, and replaying the whole changelog on each is slow. After the first
 * replay on an empty server, this class saves what the replay produced: the definition of the database and
 * of every table, view and dictionary in the databases the migrations write to, and the rows the migrations left, the
 * Liquibase changelog tables included. A later empty server gets those statements, then Liquibase runs as before,
 * validates the changelog against the restored ledger and finds nothing to apply.
 * <p>
 * The file name holds {@link #key(ClickHouseContainer)}: a digest of the changelog and every migration file, the
 * Liquibase parameters and versions, the server image, environment and config files, and the format version of this
 * class. A change to any of them gives a new file, so the changed migrations run for real on a fresh server once. When
 * a file does not load, or the changelog fails on what it restored, the file is deleted, the server is emptied and the
 * changelog is replayed: a bad file never fails a class.
 * <p>
 * Several test JVMs can share the directory (Surefire forks, several jobs on one machine). A save writes a temporary
 * file next to the target and renames it into place atomically, so a reader sees a whole file or none. Two JVMs that
 * save the same key save the same schema, so the last rename wins and nothing is lost. No lock is needed. Nothing
 * removes the files of older keys: delete the directory to reclaim them. Two JVMs migrating one server at the same
 * time (a container reused by two runs) is not supported.
 * <p>
 * Only an empty server takes part: a server some changesets already ran on (a partial apply, a reused container)
 * replays the rest as before. {@code -Dopik.test.schemaSnapshot=false} always replays.
 * {@code -Dopik.test.schemaSnapshotDir=<dir>} sets the directory, by default {@code opik-test-clickhouse-schema} under
 * {@code java.io.tmpdir}.
 */
@Slf4j
@UtilityClass
public class ClickHouseSchemaSnapshot {

    /** Bump when what {@link #save} writes, or how {@link #restore} reads it, changes: older files are then ignored. */
    private static final String FORMAT_VERSION = "1";

    private static final boolean ENABLED = Boolean
            .parseBoolean(System.getProperty("opik.test.schemaSnapshot", "true"));
    private static final Path DIRECTORY = Path.of(System.getProperty("opik.test.schemaSnapshotDir",
            Path.of(System.getProperty("java.io.tmpdir"), "opik-test-clickhouse-schema").toString()));

    private static final String MIGRATIONS = "liquibase/db-app-analytics/migrations";
    private static final String SEPARATOR = "\n-- next statement\n";
    private static final String DATABASES = "('default', '%s')".formatted(ClickHouseContainerUtils.DATABASE_NAME);
    /** Created after the tables they read from or write to, and after those tables got their rows. */
    private static final Set<String> LATE_ENGINES = Set.of("Distributed", "Dictionary", "View", "MaterializedView");
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    /** The part of the key every server shares, read once per JVM. */
    private static final Supplier<String> CHANGELOG_KEY = Suppliers.memoize(ClickHouseSchemaSnapshot::changelogKey);

    /**
     * Runs {@code changelog} on the server. An empty server first gets the saved schema when there is one; when there
     * is none, the replay on that empty server is saved for the next one.
     */
    static void migrate(ClickHouseContainer container, Runnable changelog) {
        if (ENABLED && isEmpty(container)) {
            migrate(container, file(container), changelog);
        } else {
            changelog.run();
        }
    }

    /** {@link #migrate(ClickHouseContainer, Runnable)} on an empty server, with the snapshot in {@code file}. */
    public static void migrate(ClickHouseContainer container, Path file, Runnable changelog) {
        boolean restored = restore(container, file);
        long start = System.nanoTime();
        try {
            // After a restore, Liquibase checks the restored ledger and applies only what the snapshot lacks: nothing
            changelog.run();
        } catch (RuntimeException exception) {
            if (!restored) {
                throw exception;
            }
            log.warn("The ClickHouse changelog failed on the restored schema, deleting it and replaying: '{}'", file,
                    exception);
            discard(container, file);
            restored = false;
            changelog.run();
        }
        log.info("Ran the ClickHouse changelog after '{}' in '{}' ms", restored ? "a restore" : "no restore",
                elapsedMillis(start));
        if (!restored) {
            save(container, file);
        }
    }

    private static Path file(ClickHouseContainer container) {
        return DIRECTORY.resolve("opik-test-clickhouse-schema-%s.sql".formatted(key(container)));
    }

    /**
     * What shapes the schema the changelog builds on this server: the format version of this class, the changelog,
     * every migration file (subfolders included), the Liquibase parameters and versions, the server image, its
     * environment and the files copied into it with {@code withCopyFileToContainer} (the server config). Other ways of
     * shaping a server (binds, a command, {@code withCopyToContainer}) are not read: no test server uses them.
     */
    public static String key(ClickHouseContainer container) {
        Hasher hasher = Hashing.sha256().newHasher();
        putText(hasher, CHANGELOG_KEY.get());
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

    private static String changelogKey() {
        Hasher hasher = Hashing.sha256().newHasher();
        putText(hasher, "format " + FORMAT_VERSION);
        putText(hasher, String.valueOf(new TreeMap<>(ClickHouseContainerUtils.migrationParameters())));
        // The jar names carry the versions of Liquibase and of its ClickHouse extension, which write the ledger
        putText(hasher, jarName(Liquibase.class));
        putText(hasher, jarName(ClickHouseDatabase.class));
        putTree(hasher, classpathPath(MigrationUtils.CLICKHOUSE_CHANGELOG_FILE));
        putTree(hasher, classpathPath(MIGRATIONS));
        return hasher.hash().toString();
    }

    /** Loads the saved schema into an empty server. False when there is none, or when it did not load. */
    public static boolean restore(ClickHouseContainer container, Path file) {
        if (!Files.exists(file)) {
            return false;
        }
        long start = System.nanoTime();
        try {
            load(container, Files.readString(file));
            log.info("Restored the ClickHouse schema from '{}' in '{}' ms", file, elapsedMillis(start));
            return true;
        } catch (IOException | RuntimeException exception) {
            // Mostly the server's fault (a ZooKeeper that already holds the replicas), sometimes the file's: either way
            // a replay is the safe path, and it saves the file anew
            log.warn("Could not load the saved ClickHouse schema, deleting it and replaying: '{}'", file, exception);
            discard(container, file);
            return false;
        }
    }

    private static void discard(ClickHouseContainer container, Path file) {
        delete(file);
        clear(container);
    }

    private static void load(ClickHouseContainer container, String snapshot) {
        List<String> pending = List.of(snapshot.split(SEPARATOR));
        // A view can read another view: a statement that fails waits for the next round
        while (!pending.isEmpty()) {
            List<String> failed = new ArrayList<>();
            RuntimeException last = null;
            for (String statement : pending) {
                try {
                    run(container, statement);
                } catch (RuntimeException exception) {
                    failed.add(statement);
                    last = exception;
                }
            }
            if (failed.size() == pending.size()) {
                throw new IllegalStateException("'%d' statements did not load".formatted(failed.size()), last);
            }
            pending = failed;
        }
    }

    /** Drops what a failed {@link #load} created, so the changelog replays on an empty server. */
    private static void clear(ClickHouseContainer container) {
        run(container, "DROP DATABASE IF EXISTS `%s` SYNC".formatted(ClickHouseContainerUtils.DATABASE_NAME));
        for (JsonNode table : jsonRows(container, """
                SELECT name, engine FROM system.tables WHERE database = 'default' AND NOT is_temporary
                FORMAT JSONEachRow""")) {
            run(container, "DROP %s IF EXISTS `default`.`%s` SYNC".formatted(
                    "Dictionary".equals(table.get("engine").asText()) ? "DICTIONARY" : "TABLE",
                    table.get("name").asText()));
        }
        if (!isEmpty(container)) {
            throw new IllegalStateException(
                    "Could not empty the ClickHouse server after a failed schema load. Remove the container.");
        }
    }

    /** Saves what the changelog built on an empty server, unless another JVM already did. */
    private static void save(ClickHouseContainer container, Path file) {
        if (Files.exists(file)) {
            return;
        }
        long start = System.nanoTime();
        Path temporary = null;
        try {
            String snapshot = String.join(SEPARATOR, dump(container));
            Files.createDirectories(file.getParent());
            // Never named *.sql, so nothing reads it or caches it as a snapshot
            temporary = Files.createTempFile(file.getParent(), file.getFileName() + ".", ".tmp");
            Files.writeString(temporary, snapshot);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
            temporary = null;
            log.info("Saved the ClickHouse schema to '{}' in '{}' ms", file, elapsedMillis(start));
        } catch (IOException | RuntimeException exception) {
            // Only a lost speed-up: the next empty server replays and tries again
            log.warn("Could not save the ClickHouse schema to '{}'", file, exception);
        } finally {
            if (temporary != null) {
                delete(temporary);
            }
        }
    }

    /** The database, then the tables, their rows, and last what reads from them. */
    private static List<String> dump(ClickHouseContainer container) {
        List<String> tables = new ArrayList<>();
        List<String> rows = new ArrayList<>();
        List<String> late = new ArrayList<>();
        tables.add(run(container, "SHOW CREATE DATABASE `%s` FORMAT TabSeparatedRaw"
                .formatted(ClickHouseContainerUtils.DATABASE_NAME))
                .strip()
                .replaceFirst("^CREATE DATABASE", "CREATE DATABASE IF NOT EXISTS"));
        // An inner table of a materialized view is created again with its view
        for (JsonNode table : jsonRows(container, """
                SELECT database, name, engine, create_table_query FROM system.tables
                WHERE database IN %s AND NOT is_temporary AND NOT startsWith(name, '.inner')
                ORDER BY database, name
                FORMAT JSONEachRow""".formatted(DATABASES))) {
            String createQuery = table.get("create_table_query").asText();
            if (LATE_ENGINES.contains(table.get("engine").asText())) {
                late.add(createQuery);
                continue;
            }
            tables.add(createQuery);
            String name = "`%s`.`%s`".formatted(table.get("database").asText(), table.get("name").asText());
            String data = run(container, "SELECT * FROM %s FORMAT JSONEachRow".formatted(name));
            if (!data.isBlank()) {
                rows.add("INSERT INTO %s FORMAT JSONEachRow\n%s".formatted(name, data.strip()));
            }
        }
        return Stream.of(tables, rows, late).flatMap(List::stream).toList();
    }

    private static boolean isEmpty(ClickHouseContainer container) {
        return "0".equals(run(container,
                "SELECT count() FROM system.tables WHERE database IN %s".formatted(DATABASES)).strip());
    }

    private static List<JsonNode> jsonRows(ClickHouseContainer container, String query) {
        return run(container, query).lines()
                .filter(line -> !line.isBlank())
                .map(JsonUtils::getJsonNodeFromString)
                .toList();
    }

    private static String run(ClickHouseContainer container, String statement) {
        var request = HttpRequest
                .newBuilder(URI.create("http://%s:%d/?wait_end_of_query=1"
                        .formatted(container.getHost(), container.getMappedPort(8123))))
                .header("X-ClickHouse-User", container.getUsername())
                .header("X-ClickHouse-Key", container.getPassword())
                .POST(HttpRequest.BodyPublishers.ofString(statement, StandardCharsets.UTF_8))
                .build();
        try {
            var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("ClickHouse answered '%d' to '%s': '%s'".formatted(
                        response.statusCode(), statement.lines().findFirst().orElse(""), response.body().strip()));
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
            for (Path file : files.filter(Files::isRegularFile).sorted(Comparator.naturalOrder()).toList()) {
                putText(hasher, root.relativize(file).toString().replace('\\', '/'));
                putBytes(hasher, Files.readAllBytes(file));
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static String jarName(Class<?> type) {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).getFileName().toString();
        } catch (URISyntaxException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static Path classpathPath(String name) {
        try {
            return Path.of(Objects.requireNonNull(ClickHouseSchemaSnapshot.class.getClassLoader().getResource(name),
                    name).toURI());
        } catch (URISyntaxException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            log.warn("Could not delete '{}'", path, exception);
        }
    }

    private static long elapsedMillis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
