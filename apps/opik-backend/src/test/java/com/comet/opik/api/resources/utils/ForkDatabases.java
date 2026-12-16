package com.comet.opik.api.resources.utils;

import com.google.common.hash.Hashing;
import com.google.common.io.Resources;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.utility.TestcontainersConfiguration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Off by default: with {@code -Dopik.test.databasePerFork=true} the test JVMs that Surefire forks
 * share one MySQL server and one ClickHouse server (with its ZooKeeper), and each JVM gets its own database on them,
 * {@code opik_<fork number>}. Redis and MinIO get one server per JVM.
 * <p>
 * The servers are found by the other JVMs through Testcontainers reuse, so reuse must be enabled. Finding or starting
 * a shared server, and creating a database on it, happen under a lock that all the test JVMs of the machine share.
 * Without the property nothing here is used: one database named {@code opik}, as before.
 */
@Slf4j
@UtilityClass
public class ForkDatabases {

    public static final boolean ENABLED = Boolean.getBoolean("opik.test.databasePerFork");
    /** The database of a JVM when the property is off, and the one the ClickHouse changelog is applied to. */
    public static final String BASE_NAME = "opik";

    /** {@code _<fork number>}, set for every test JVM by the Surefire configuration in the pom. */
    private static final String FORK_SUFFIX_PROPERTY = "opik.test.forkSuffix";
    private static final String NETWORK_NAME = "opik-test-forks";
    /** The read-only accounts of a ClickHouse server are granted on the databases of this many forks. */
    private static final int MAX_FORKS = 8;
    private static final Pattern READ_ONLY_GRANT = Pattern.compile(
            "^( *<query>GRANT SELECT ON )%s(\\.\\w+</query>\\R)".formatted(BASE_NAME), Pattern.MULTILINE);
    private static final Pattern READ_ONLY_ROW_POLICIES = Pattern.compile(
            "^( *<)%1$s(>\\R.*?^ *</)%1$s(>\\R)".formatted(BASE_NAME), Pattern.MULTILINE | Pattern.DOTALL);
    private static final Path LOCK_DIRECTORY = Path.of(System.getProperty("java.io.tmpdir"));

    private static final String FORK_SUFFIX = ENABLED ? readForkSuffix() : "";
    private static final Lock LOCK = new Lock();
    private static final Network SHARED_NETWORK = new SharedNetwork();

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

    /** The network of the shared ClickHouse and ZooKeeper: the same Docker network in every test JVM. */
    public static Network sharedNetwork() {
        return SHARED_NETWORK;
    }

    /**
     * {@code users.xml} with the grants and the row policies of its read-only accounts repeated for the database of
     * each fork: the file names the database, and accounts defined in it are read-only to SQL. A file, not content, so
     * that the schema snapshot key covers it. The same path and text in every test JVM, so they all find the same
     * server for reuse.
     */
    public static Path readOnlyUsersFile() {
        String config = readOnlyUsersConfig();
        Path file = LOCK_DIRECTORY.resolve("opik-test-users-%s.xml".formatted(
                Hashing.sha256().hashString(config, StandardCharsets.UTF_8).toString().substring(0, 16)));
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
        String config;
        try {
            config = Resources.toString(Resources.getResource("users.xml"), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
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
        private FileLock fileLock;

        private void acquire() {
            threads.lock();
            if (threads.getHoldCount() > 1) {
                return;
            }
            try {
                channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                fileLock = channel.lock();
            } catch (IOException exception) {
                threads.unlock();
                throw new UncheckedIOException(exception);
            }
        }

        private void release() {
            try {
                if (threads.getHoldCount() == 1) {
                    fileLock.release();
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
    private static final class SharedNetwork implements Network {

        private volatile String id;

        @Override
        public String getId() {
            if (id == null) {
                id = locked(SharedNetwork::findOrCreate);
            }
            return id;
        }

        private static String findOrCreate() {
            var client = DockerClientFactory.instance().client();
            return client.listNetworksCmd().withNameFilter(NETWORK_NAME).exec().stream()
                    .filter(network -> NETWORK_NAME.equals(network.getName()))
                    .map(com.github.dockerjava.api.model.Network::getId)
                    .findFirst()
                    .orElseGet(() -> {
                        log.info("Creating the Docker network of the shared test servers, name '{}'", NETWORK_NAME);
                        return client.createNetworkCmd()
                                .withName(NETWORK_NAME)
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
