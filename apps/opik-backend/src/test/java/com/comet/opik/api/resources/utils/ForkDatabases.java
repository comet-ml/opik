package com.comet.opik.api.resources.utils;

import com.google.common.hash.Hashing;
import com.google.common.io.Resources;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.core.ConditionTimeoutException;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.utility.TestcontainersConfiguration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.awaitility.Awaitility.await;

/**
 * Off by default: with {@code -Dopik.test.databasePerFork=true} the test JVMs that Surefire forks
 * share one MySQL server and one ClickHouse server (with its ZooKeeper), and each JVM gets its own database on them,
 * {@code opik_<fork number>}. Redis and MinIO get one server per JVM.
 * <p>
 * The servers are found by the other JVMs through Testcontainers reuse, so reuse must be enabled. Finding or starting
 * a shared server, and creating a database on it, happen under a lock that all the test JVMs of the machine share.
 * One run with the property at a time on a machine: a second run would use, and drop, the same databases.
 * Without the property nothing here is used: one database named {@code opik}.
 */
@Slf4j
@UtilityClass
public class ForkDatabases {

    public static final boolean ENABLED = Boolean.getBoolean("opik.test.databasePerFork");
    /** The database of a JVM when the property is off, and the one the ClickHouse changelog is applied to. */
    public static final String BASE_NAME = "opik";

    /** {@code _<fork number>}, set for every test JVM by the Surefire configuration in the pom. */
    private static final String FORK_SUFFIX_PROPERTY = "opik.test.forkSuffix";
    /** The read-only accounts of a ClickHouse server are granted on the databases of this many forks. */
    static final int MAX_FORKS = 8;
    private static final Pattern READ_ONLY_GRANT = Pattern.compile(
            "^( *<query>GRANT SELECT ON )%s(\\.\\w+</query>\\R)".formatted(BASE_NAME), Pattern.MULTILINE);
    private static final Pattern READ_ONLY_ROW_POLICIES = Pattern.compile(
            "^( *<)%1$s(>\\R.*?^ *</)%1$s(>\\R)".formatted(BASE_NAME), Pattern.MULTILINE | Pattern.DOTALL);
    private static final Path LOCK_DIRECTORY = Path.of(System.getProperty("java.io.tmpdir"));

    private static final String FORK_SUFFIX = ENABLED ? readForkSuffix() : "";
    private static final Lock LOCK = new Lock();

    /** {@code opik}, or {@code opik_<fork number>} with a database for each fork. */
    public static String databaseName() {
        return "%s%s".formatted(BASE_NAME, FORK_SUFFIX);
    }

    /** The database of fork {@code fork}, with a database for each fork. */
    static String databaseName(int fork) {
        return "%s_%d".formatted(BASE_NAME, fork);
    }

    /** True for a reusable server when each fork has its own database: the other test JVMs use it too. */
    static boolean isSharedByForks(GenericContainer<?> container) {
        return ENABLED && container.isShouldBeReused();
    }

    /** Starts a server the test JVMs share under their lock, so only one of them creates it. */
    static void startLockedIfShared(GenericContainer<?> container, Runnable start) {
        if (isSharedByForks(container)) {
            locked(start);
        } else {
            start.run();
        }
    }

    /** Never stops a server the test JVMs share: another JVM may still use it. */
    static void stopUnlessShared(GenericContainer<?> container, Runnable stop) {
        if (!isSharedByForks(container)) {
            stop.run();
        }
    }

    /** The value of the label that gives this JVM its own container of a kind that is not shared. */
    public static String forkLabel() {
        return FORK_SUFFIX;
    }

    /**
     * The network of the shared ClickHouse and ZooKeeper: the same Docker network in every test JVM. Its name follows
     * {@code serverDefinition}, what the ClickHouse server is created from: ZooKeeper keeps the tables of the server it
     * served, so a new ClickHouse server needs a new ZooKeeper too. If you remove one of the two containers by hand,
     * remove the other one as well.
     */
    static Network sharedNetwork(List<String> serverDefinition) {
        return new SharedNetwork("opik-test-forks-%s".formatted(digest(String.join("\n", serverDefinition))));
    }

    private static String digest(String content) {
        return Hashing.sha256().hashString(content, StandardCharsets.UTF_8).toString().substring(0, 16);
    }

    /**
     * {@code users.xml} with the grants and the row policies of its read-only accounts repeated for the database of
     * each fork: the file names the database, and accounts defined in it are read-only to SQL. A file, not content, so
     * that the schema snapshot key covers it. The same path and text in every test JVM, so they all find the same
     * server for reuse.
     */
    public static Path readOnlyUsersFile() {
        String config = readOnlyUsersConfig();
        Path file = LOCK_DIRECTORY.resolve("opik-test-users-%s.xml".formatted(digest(config)));
        try {
            if (!Files.exists(file)) {
                // Another JVM may write it at the same time: each writes its own file, then moves it in place
                Path written = Files.writeString(Files.createTempFile(LOCK_DIRECTORY, "opik-test-users", ".xml"),
                        config);
                Files.move(written, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        return file;
    }

    static String readOnlyUsersConfig() {
        String config = resource("users.xml");
        for (var pattern : new Pattern[]{READ_ONLY_GRANT, READ_ONLY_ROW_POLICIES}) {
            var matcher = pattern.matcher(config);
            if (!matcher.find()) {
                throw new IllegalStateException("users.xml has nothing that matches '%s'".formatted(pattern));
            }
            config = matcher.replaceAll(match -> Matcher.quoteReplacement("%s%s".formatted(match.group(),
                    IntStream.rangeClosed(1, MAX_FORKS)
                            .mapToObj(ForkDatabases::databaseName)
                            .map(database -> IntStream.rangeClosed(1, match.groupCount())
                                    .mapToObj(match::group)
                                    .collect(Collectors.joining(database)))
                            .collect(Collectors.joining()))));
        }
        return config;
    }

    static String resource(String name) {
        try {
            return Resources.toString(Resources.getResource(name), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /**
     * Runs {@code action} while no other thread or test JVM of this machine runs one. It is one lock for all the
     * shared servers on purpose: a file lock belongs to the process, so with a lock for each server the operating
     * system reports a deadlock when two JVMs each hold one and each wait for the other, in different threads.
     */
    public static <T> T locked(Supplier<T> action) {
        LOCK.acquire();
        try {
            return action.get();
        } finally {
            LOCK.release();
        }
    }

    public static void locked(Runnable action) {
        locked(() -> {
            action.run();
            return null;
        });
    }

    private static String readForkSuffix() {
        if (!TestcontainersConfiguration.getInstance().environmentSupportsReuse()) {
            throw new IllegalStateException(
                    "A database for each fork needs Testcontainers reuse: set TESTCONTAINERS_REUSE_ENABLE=true");
        }
        String suffix = System.getProperty(FORK_SUFFIX_PROPERTY, "");
        if (!suffix.matches("_[1-9]\\d{0,2}") || Integer.parseInt(suffix.substring(1)) > MAX_FORKS) {
            throw new IllegalStateException(
                    "A database for each fork needs a fork number from 1 to %d in '%s', value '%s'"
                            .formatted(MAX_FORKS, FORK_SUFFIX_PROPERTY, suffix));
        }
        return suffix;
    }

    /** A thread lock for this JVM, then a file lock for the other JVMs. The same thread can take it again. */
    private static final class Lock {

        private final ReentrantLock threads = new ReentrantLock();
        private final Path file = LOCK_DIRECTORY.resolve("opik-test-forks.lock");
        private FileChannel channel;

        private void acquire() {
            threads.lock();
            if (threads.getHoldCount() > 1) {
                return;
            }
            try {
                channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            } catch (IOException exception) {
                threads.unlock();
                throw new UncheckedIOException(exception);
            }
            try {
                // Same thread: an interrupt during tryLock would close the channel
                await().atMost(ClickHouseSchemaSnapshot.LOCK_WAIT).pollInSameThread().pollDelay(Duration.ZERO)
                        .pollInterval(Duration.ofMillis(200))
                        .until(() -> ClickHouseSchemaSnapshot.tryLock(channel));
            } catch (ConditionTimeoutException exception) {
                release();
                throw new IllegalStateException(
                        "Another test JVM held the lock of the shared servers too long, wait '%s', file '%s'"
                                .formatted(ClickHouseSchemaSnapshot.LOCK_WAIT, file),
                        exception);
            } catch (RuntimeException exception) {
                release();
                throw exception;
            }
        }

        private void release() {
            try {
                if (threads.getHoldCount() == 1) {
                    // Closing the channel releases the file lock
                    channel.close();
                }
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            } finally {
                threads.unlock();
            }
        }
    }

    /**
     * A Docker network with a fixed name, created by the first JVM that needs it. A container on a network that
     * {@link Network#newNetwork()} creates differs from JVM to JVM, so the other JVMs would never find it for reuse.
     * It is not removed: it lives as long as the reused containers on it.
     */
    @RequiredArgsConstructor
    private static final class SharedNetwork implements Network {

        private final String name;
        private volatile String id;

        @Override
        public String getId() {
            if (id == null) {
                id = locked(this::findOrCreate);
            }
            return id;
        }

        private String findOrCreate() {
            var client = DockerClientFactory.instance().client();
            return client.listNetworksCmd().withNameFilter(name).exec().stream()
                    .filter(network -> name.equals(network.getName()))
                    .map(com.github.dockerjava.api.model.Network::getId)
                    .findFirst()
                    .orElseGet(() -> {
                        log.info("Creating the Docker network of the shared test servers, name '{}'", name);
                        return client.createNetworkCmd()
                                .withName(name)
                                .withLabels(Map.of("opik.test.forks", "true"))
                                .exec()
                                .getId();
                    });
        }

        @Override
        public void close() {
            // Other test JVMs still use it
        }
    }
}
