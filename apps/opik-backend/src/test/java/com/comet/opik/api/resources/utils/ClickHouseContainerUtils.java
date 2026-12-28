package com.comet.opik.api.resources.utils;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import com.google.common.collect.Sets;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public class ClickHouseContainerUtils {

    public static final String DATABASE_NAME = ForkDatabases.databaseName();
    public static final String DATABASE_NAME_VARIABLE = "ANALYTICS_DB_DATABASE_NAME";
    private static final DockerImageName CLICKHOUSE_IMAGE = DockerImageName.parse(
            "clickhouse/clickhouse-server:26.3.62.3-alpine");
    private static final DockerImageName ZOOKEEPER_IMAGE = DockerImageName.parse("zookeeper:3.9.7");
    private static final Map<String, String> CLICKHOUSE_ENV = Map.of("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1");
    private static final Map<String, String> ZOOKEEPER_ENV = Map.of("JVMFLAGS", "-Xmx512m");
    private static final String CONFIG_FILE = "clickhouse.xml";
    private static final String TIMEZONE_FILE = "timezone.xml";
    /**
     * A limit, not a reservation. Measured with 2 forks on the slowest test classes, on a machine with 16 GB: queries
     * failed on the memory limit with 6144 and with 8192, and none did with 10240. Other fork counts or machines need
     * their own measurement.
     */
    private static final long SHARED_SERVER_MEMORY_BYTES = Long.getLong("opik.test.sharedClickHouseMemoryMb", 10240L)
            * 1024 * 1024;
    /** A new setting of the shared ClickHouse or ZooKeeper container also goes in this list, see {@code sharedNetwork}. */
    private static final Network NETWORK = ForkDatabases.ENABLED
            ? ForkDatabases.sharedNetwork(List.of(CLICKHOUSE_IMAGE.asCanonicalNameString(),
                    ZOOKEEPER_IMAGE.asCanonicalNameString(), new TreeMap<>(CLICKHOUSE_ENV).toString(),
                    new TreeMap<>(ZOOKEEPER_ENV).toString(),
                    String.valueOf(SHARED_SERVER_MEMORY_BYTES),
                    ForkDatabases.resource(CONFIG_FILE), ForkDatabases.resource(TIMEZONE_FILE),
                    ForkDatabases.readOnlyUsersConfig()))
            : Network.newNetwork();
    private static final Set<GenericContainer<?>> CONTAINERS = Sets.newConcurrentHashSet();

    /** From {@code config-test.yml}: a factory built in code is not validated, so it would otherwise carry 0. */
    private static final int CLIENT_MAX_OPEN_CONNECTIONS = TestConfigUtils.loadConfigTest()
            .getDatabaseAnalytics().getClientMaxOpenConnections();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            CONTAINERS.forEach(container -> {
                // A server the test JVMs share outlives this one
                if (container.isRunning() && !ForkDatabases.isSharedByForks(container)) {
                    container.stop();
                }
            });
            NETWORK.close();
        }));
    }

    public static ClickHouseContainer newClickHouseContainer() {
        return newClickHouseContainer(true);
    }

    public static ClickHouseContainer newClickHouseContainer(boolean reusable) {
        ClickHouseContainer container = new ForkAwareClickHouseContainer(
                CLICKHOUSE_IMAGE)
                .withReuse(reusable)
                // Same server default timezone as the Helm and docker-compose deployments.
                .withCopyFileToContainer(MountableFile.forClasspathResource(TIMEZONE_FILE),
                        "/etc/clickhouse-server/config.d/timezone.xml");

        if (reusable && ForkDatabases.ENABLED) {
            // The server sizes its caches and its own limit from the container limit. Without one it takes them from
            // the memory of the machine, which the test JVMs also need.
            container.withCreateContainerCmdModifier(command -> command.getHostConfig()
                    .withMemory(SHARED_SERVER_MEMORY_BYTES)
                    .withMemorySwap(SHARED_SERVER_MEMORY_BYTES));
        }

        CONTAINERS.add(container);

        return container;
    }

    public static GenericContainer<?> newZookeeperContainer() {
        return newZookeeperContainer(true, NETWORK);
    }

    public static GenericContainer<?> newZookeeperContainer(boolean reusable, Network network) {
        var container = new ForkAwareContainer(ZOOKEEPER_IMAGE)
                .withExposedPorts(2181)
                .withNetworkAliases("zookeeper")
                .withNetwork(network)
                .withReuse(reusable)
                .withEnv(ZOOKEEPER_ENV);

        CONTAINERS.add(container);

        return container;
    }

    public static ClickHouseContainer newClickHouseContainer(GenericContainer<?> zooKeeperContainer) {
        return newClickHouseContainer(true, NETWORK, zooKeeperContainer);
    }

    public static ClickHouseContainer newClickHouseContainer(boolean reusable, Network network,
            GenericContainer<?> zooKeeperContainer) {
        var container = baseClickHouseContainer(reusable, network, zooKeeperContainer);
        // Provision the production-shape Agent Insights read-only user globally
        // (settings profile, user, per-table SELECT grants, row policies; mirrors
        // provision_agent_insights_readonly_user.sh). Loaded at server startup.
        String path = "/etc/clickhouse-server/users.d/users.xml";
        return ForkDatabases.ENABLED
                ? container.withCopyFileToContainer(MountableFile.forHostPath(ForkDatabases.readOnlyUsersFile(), 0644),
                        path)
                : container.withCopyFileToContainer(MountableFile.forClasspathResource("users.xml"), path);
    }

    /**
     * Without the read-only accounts of {@code users.xml}, for a test that provisions them itself through SQL: accounts
     * defined in {@code users.xml} are read-only to SQL.
     */
    public static ClickHouseContainer newClickHouseContainerWithoutReadOnlyUsers(Network network,
            GenericContainer<?> zooKeeperContainer) {
        return baseClickHouseContainer(false, network, zooKeeperContainer);
    }

    private static ClickHouseContainer baseClickHouseContainer(boolean reusable, Network network,
            GenericContainer<?> zooKeeperContainer) {

        try {

            ClickHouseContainer container = newClickHouseContainer(reusable);

            if (zooKeeperContainer != null) {
                container.dependsOn(zooKeeperContainer);
            }

            CONTAINERS.add(container);

            return container
                    .withReuse(reusable)
                    .withNetworkAliases("clickhouse")
                    .withEnv(CLICKHOUSE_ENV)
                    .withNetwork(network)
                    // Default user and password for test containers are test:test while for clickhouse it's default user and no password.
                    // We need to override the default user and password so that we can use the same credentials as test containers.
                    .withUsername("default")
                    .withPassword("")
                    .withCopyFileToContainer(MountableFile.forClasspathResource(CONFIG_FILE),
                            "/etc/clickhouse-server/config.d/clickhouse.xml");

        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static DatabaseAnalyticsFactory newDatabaseAnalyticsFactory(ClickHouseContainer clickHouseContainer,
            String databaseName) {
        var databaseAnalyticsFactory = new DatabaseAnalyticsFactory();
        databaseAnalyticsFactory.setProtocol(DatabaseAnalyticsFactory.Protocol.HTTP);
        databaseAnalyticsFactory.setHost(clickHouseContainer.getHost());
        databaseAnalyticsFactory.setPort(clickHouseContainer.getMappedPort(8123));
        databaseAnalyticsFactory.setUsername(clickHouseContainer.getUsername());
        databaseAnalyticsFactory.setPassword(clickHouseContainer.getPassword());
        databaseAnalyticsFactory.setDatabaseName(databaseName);
        databaseAnalyticsFactory.setClientMaxOpenConnections(CLIENT_MAX_OPEN_CONNECTIONS);
        return databaseAnalyticsFactory;
    }

    public static Map<String, String> migrationParameters() {
        return migrationParameters(DATABASE_NAME);
    }

    static Map<String, String> migrationParameters(String databaseName) {
        return Map.of(DATABASE_NAME_VARIABLE, databaseName);
    }

    /**
     * The database the changelog is applied to on this server. On a server the forks share it is the base database,
     * which every fork then copies: the changelog keeps one ledger for the whole server, so it can run for one
     * database name only. On any other server it is the database of this JVM, so a schema snapshot of such a server is
     * saved once for each fork number.
     */
    static String changelogDatabaseName(ClickHouseContainer container) {
        return ForkDatabases.isSharedByForks(container) ? ForkDatabases.BASE_NAME : DATABASE_NAME;
    }

    /** Finds or starts a shared server under the lock of the test JVMs, and never stops it. */
    private static class ForkAwareClickHouseContainer extends ClickHouseContainer {

        ForkAwareClickHouseContainer(DockerImageName image) {
            super(image);
        }

        @Override
        protected void doStart() {
            ForkDatabases.startLockedIfShared(this, super::doStart);
        }

        @Override
        public void stop() {
            ForkDatabases.stopUnlessShared(this, super::stop);
        }
    }

    private static class ForkAwareContainer extends GenericContainer<ForkAwareContainer> {

        ForkAwareContainer(DockerImageName image) {
            super(image);
        }

        @Override
        protected void doStart() {
            ForkDatabases.startLockedIfShared(this, super::doStart);
        }

        @Override
        public void stop() {
            ForkDatabases.stopUnlessShared(this, super::stop);
        }
    }
}
