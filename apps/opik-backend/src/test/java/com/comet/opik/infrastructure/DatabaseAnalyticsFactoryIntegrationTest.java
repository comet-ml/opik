package com.comet.opik.infrastructure;

import com.clickhouse.client.api.Client;
import com.clickhouse.client.api.insert.InsertSettings;
import com.clickhouse.client.api.query.GenericRecord;
import com.clickhouse.data.ClickHouseFormat;
import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.infrastructure.db.ClickHouseErrorCodes;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.lifecycle.Startables;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DatabaseAnalyticsFactoryIntegrationTest {

    private ClickHouseContainer clickhouse;

    @BeforeAll
    void setUp() {
        clickhouse = ClickHouseContainerUtils.newClickHouseContainer(false);
        Startables.deepStart(clickhouse).join();
    }

    @AfterAll
    void tearDown() {
        if (clickhouse != null && clickhouse.isRunning()) {
            clickhouse.stop();
        }
    }

    @Test
    @DisplayName("clientMaxOpenConnections sizes the v2 client's connection pool")
    void clientMaxOpenConnectionsSizesTheV2Pool() {
        var maxOpenConnections = RandomUtils.secure().randomInt(11, 101);
        var factory = factoryWith("");
        factory.setClientMaxOpenConnections(maxOpenConnections);

        try (Client client = factory.buildClient()) {
            assertThat(client.getConfiguration()).containsEntry("max_open_connections",
                    String.valueOf(maxOpenConnections));
        }
    }

    @Test
    @DisplayName("pool metrics report a request waiting for a connection while every connection is leased")
    void poolMetricsReportPendingRequestsWhenThePoolIsFull() throws Exception {
        var table = "pool_metrics_%s".formatted(RandomStringUtils.secure().nextAlphabetic(12).toLowerCase());
        var factory = factoryWith("");
        factory.setClientMaxOpenConnections(1);
        var poolMetrics = new ClickHouseClientPoolMetrics();
        var release = new CountDownLatch(1);

        try (Client client = factory.buildClient(poolMetrics)) {
            client.query("CREATE TABLE %s (name String) ENGINE = Memory".formatted(table)).get().close();

            var insert = client.insert(table, out -> {
                awaitRelease(release);
                out.write("{\"name\":\"%s\"}%n".formatted(table).getBytes(StandardCharsets.UTF_8));
            }, ClickHouseFormat.JSONEachRow, new InsertSettings());
            var leased = ClickHouseClientPoolMetrics.PoolStats.builder()
                    .max(1)
                    .leased(1)
                    .available(0)
                    .pending(0)
                    .build();
            await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> assertThat(poolMetrics.stats()).contains(leased));

            var query = client.query("SELECT 1");
            var waiting = leased.toBuilder()
                    .pending(1)
                    .build();
            await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> assertThat(poolMetrics.stats()).contains(waiting));

            release.countDown();
            insert.get(10, TimeUnit.SECONDS).close();
            query.get(10, TimeUnit.SECONDS).close();
        } finally {
            release.countDown();
        }
    }

    private static void awaitRelease(CountDownLatch release) throws IOException {
        try {
            release.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException(exception);
        }
    }

    @Test
    @DisplayName("max_open_connections in queryParameters does not size the v2 client's connection pool")
    void maxOpenConnectionsInQueryParametersDoesNotSizeTheV2Pool() {
        var maxOpenConnections = RandomUtils.secure().randomInt(11, 129);
        var factory = factoryWith("max_open_connections=%d".formatted(maxOpenConnections));

        try (Client client = factory.buildClient()) {
            assertThat(client.getConfiguration()).doesNotContainEntry("max_open_connections",
                    String.valueOf(maxOpenConnections));
        }
    }

    /**
     * The configured cadence, read from the same {@code config-test.yml} the app boots with rather than restated here,
     * so this suite cannot drift from it. A factory built in code carries the primitive's 0, so a suite exercising the
     * guard has to set the value it is exercising.
     */
    private static final int CONFIGURED_PROGRESS_HEADER_CADENCE_MS = TestConfigUtils.loadConfigTest()
            .getDatabaseAnalytics().getHttpHeadersProgressIntervalMs();

    private DatabaseAnalyticsFactory factoryWith(String queryParameters) {
        var factory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickhouse, "default");
        factory.setQueryParameters(queryParameters);
        factory.setHttpHeadersProgressIntervalMs(CONFIGURED_PROGRESS_HEADER_CADENCE_MS);
        return factory;
    }

    private Stream<Arguments> queryParametersScenarios() {
        return Stream.of(
                // custom_http_params entries are applied as ClickHouse server settings
                Arguments.of("server settings applied",
                        "custom_http_params=max_query_size=123456789,async_insert=1,wait_for_async_insert=1",
                        null, null, null,
                        Map.of("max_query_size", "123456789", "async_insert", "1", "wait_for_async_insert", "1")),
                // top-level driver option coexists with custom_http_params; server settings still apply
                Arguments.of("mixed driver and server params",
                        "compress=1&custom_http_params=max_query_size=7777777,async_insert=1",
                        null, null, null,
                        Map.of("max_query_size", "7777777", "async_insert", "1")),
                // the field overrides async_insert_busy_timeout_max_ms; siblings and driver options are preserved
                Arguments.of("override applied",
                        "auto_discovery=true&failover=3&custom_http_params=async_insert_busy_timeout_max_ms=250,max_query_size=123456789",
                        7000, null, null,
                        Map.of("async_insert_busy_timeout_max_ms", "7000", "max_query_size", "123456789")),
                // no top-level driver options: the override is serialized as custom_http_params only
                Arguments.of("override applied without driver options",
                        "custom_http_params=async_insert_busy_timeout_max_ms=250,max_query_size=123456789",
                        7000, null, null,
                        Map.of("async_insert_busy_timeout_max_ms", "7000", "max_query_size", "123456789")),
                // null queryParameters + field set: the override is injected (custom_http_params is synthesized)
                Arguments.of("null query parameters",
                        null,
                        7000, null, null,
                        Map.of("async_insert_busy_timeout_max_ms", "7000")),
                // blank (whitespace) queryParameters + field set: treated like null — the override is injected
                Arguments.of("blank query parameters",
                        "   ",
                        7000, null, null,
                        Map.of("async_insert_busy_timeout_max_ms", "7000")),
                // max field unset: the queryParameters value is kept
                Arguments.of("max value kept",
                        "custom_http_params=async_insert_busy_timeout_max_ms=250,max_query_size=123456789",
                        null, null, null,
                        Map.of("async_insert_busy_timeout_max_ms", "250", "max_query_size", "123456789")),
                // max setting absent from the chain: the override is injected (custom_http_params is present)
                Arguments.of("max injected when absent",
                        "custom_http_params=max_query_size=123456789",
                        7000, null, null,
                        Map.of("async_insert_busy_timeout_max_ms", "7000", "max_query_size", "123456789")),
                // min field overridden when present, same as the max field
                Arguments.of("min override applied",
                        "custom_http_params=async_insert_busy_timeout_min_ms=100,max_query_size=123456789",
                        null, 30, null,
                        Map.of("async_insert_busy_timeout_min_ms", "30", "max_query_size", "123456789")),
                // min field unset: the queryParameters value is kept
                Arguments.of("min value kept",
                        "custom_http_params=async_insert_busy_timeout_min_ms=100,max_query_size=123456789",
                        null, null, null,
                        Map.of("async_insert_busy_timeout_min_ms", "100", "max_query_size", "123456789")),
                // min setting absent from the chain: the override is injected the same way
                Arguments.of("min injected when absent",
                        "custom_http_params=max_query_size=123456789",
                        null, 30, null,
                        Map.of("async_insert_busy_timeout_min_ms", "30", "max_query_size", "123456789")),
                // max_data_size is NOT pinned by Opik, so it is injected whenever the field is set, even if absent
                Arguments.of("max data size injected when absent",
                        "custom_http_params=max_query_size=123456789",
                        null, null, 52428800L,
                        Map.of("async_insert_max_data_size", "52428800", "max_query_size", "123456789")),
                // when present in the chain, the field value wins
                Arguments.of("max data size override applied",
                        "custom_http_params=async_insert_max_data_size=10485760,max_query_size=123456789",
                        null, null, 52428800L,
                        Map.of("async_insert_max_data_size", "52428800", "max_query_size", "123456789")),
                // present in the chain but field unset: nothing injected, the chain value is preserved (not stripped)
                Arguments.of("max data size value kept",
                        "custom_http_params=async_insert_max_data_size=20971520,max_query_size=123456789",
                        null, null, null,
                        Map.of("async_insert_max_data_size", "20971520", "max_query_size", "123456789")),
                // absent and field unset: nothing injected, so ClickHouse keeps its default (10 MiB) — the upgrade-safe case
                Arguments.of("max data size not injected when unset",
                        "custom_http_params=max_query_size=123456789",
                        null, null, null,
                        Map.of("async_insert_max_data_size", "10485760", "max_query_size", "123456789")),
                // all overrides together: max/min override values present in the chain, max_data_size injected though absent
                Arguments.of("all overrides applied",
                        "custom_http_params=async_insert_busy_timeout_max_ms=250,async_insert_busy_timeout_min_ms=100",
                        7000, 30, 52428800L,
                        Map.of("async_insert_busy_timeout_max_ms", "7000", "async_insert_busy_timeout_min_ms", "30",
                                "async_insert_max_data_size", "52428800")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("queryParametersScenarios")
    void appliesQueryParametersOverridesWithR2dbcClient(
            String name,
            String queryParameters,
            Integer asyncInsertBusyTimeoutMaxMsOverride,
            Integer asyncInsertBusyTimeoutMinMsOverride,
            Long asyncInsertMaxDataSizeOverride,
            Map<String, String> expectedSettings) {
        var factory = factoryWith(queryParameters);
        factory.setAsyncInsertBusyTimeoutMaxMs(asyncInsertBusyTimeoutMaxMsOverride);
        factory.setAsyncInsertBusyTimeoutMinMs(asyncInsertBusyTimeoutMinMsOverride);
        factory.setAsyncInsertMaxDataSize(asyncInsertMaxDataSizeOverride);

        var actualSettings = readSettings(factory.build(), expectedSettings.keySet());

        assertThat(actualSettings).isEqualTo(expectedSettings);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("queryParametersScenarios")
    void appliesQueryParametersOverridesWithV2Client(
            String name,
            String queryParameters,
            Integer asyncInsertBusyTimeoutMaxMsOverride,
            Integer asyncInsertBusyTimeoutMinMsOverride,
            Long asyncInsertMaxDataSizeOverride,
            Map<String, String> expectedSettings) {
        var factory = factoryWith(queryParameters);
        factory.setAsyncInsertBusyTimeoutMaxMs(asyncInsertBusyTimeoutMaxMsOverride);
        factory.setAsyncInsertBusyTimeoutMinMs(asyncInsertBusyTimeoutMinMsOverride);
        factory.setAsyncInsertMaxDataSize(asyncInsertMaxDataSizeOverride);

        try (var client = factory.buildClient()) {
            var actualSettings = readSettings(client, expectedSettings.keySet());

            assertThat(actualSettings).isEqualTo(expectedSettings);
        }
    }

    @Test
    @DisplayName("R2DBC connection factory: driver-level options do not leak into ClickHouse server settings")
    void driverOptionsAreNotAppliedAsServerSettingsWithR2dbc() {
        var factory = factoryWith("compress=1&auto_discovery=true&failover=3");

        var actualSettings = readSettings(factory.build(), "auto_discovery", "failover");

        assertThat(actualSettings).isEmpty();
    }

    @Test
    @DisplayName("driver-level top-level entries do not leak into ClickHouse server settings")
    void driverOptionsAreNotAppliedAsServerSettingsWithV2Client() {
        var factory = factoryWith("compress=1&auto_discovery=true&failover=3");

        try (Client client = factory.buildClient()) {
            // These are driver-side keys and should not be reflected as server settings.
            // `compress` exists as a CH setting too — verify the client still ran and server
            // didn't misinterpret the driver flag as the server setting value.
            Map<String, String> observed = readSettings(client, "auto_discovery", "failover");

            assertThat(observed).isEmpty();
        }
    }

    @Test
    @DisplayName("a factory built in code, which skips validation, omits the cadence rather than sending 0")
    void factoryBuiltInCodeOmitsTheCadence() {
        // Programmatic construction bypasses Bean Validation, so the primitive keeps its 0 — DatabaseAnalyticsModule
        // #buildReadOnlyClient and the suites that call build() directly. Sending a value that @Min would reject
        // overrides the server's own cadence with "no throttle"; omitting it inherits the server default, which is
        // what an unconfigured factory should do. Deliberately not factoryWith(), which sets a cadence.
        var factory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickhouse, "default");

        var actualSettings = readSettings(factory.build(), "http_headers_progress_interval_ms");

        assertThat(actualSettings).isEqualTo(Map.of("http_headers_progress_interval_ms", "100"));
    }

    @Test
    @DisplayName("R2DBC connection carries the progress-header cadence that keeps responses under Apache HC's cap")
    void r2dbcConnectionCarriesTheProgressHeaderCadence() {
        var factory = factoryWith(null);

        var actualSettings = readSettings(factory.build(), "http_headers_progress_interval_ms");

        assertThat(actualSettings)
                .isEqualTo(Map.of("http_headers_progress_interval_ms",
                        String.valueOf(CONFIGURED_PROGRESS_HEADER_CADENCE_MS)));
    }

    @Test
    @DisplayName("v2 client does not carry the progress-header cadence, which a readonly=1 user would reject")
    void v2ClientDoesNotCarryTheProgressHeaderCadence() {
        // The guard is clickhouse-r2dbc's alone, and DatabaseAnalyticsModule#buildReadOnlyClient builds a bare factory
        // for a user whose profile is readonly=1 with a two-setting allowlist — sending anything else fails every read
        // that user makes. This is that factory's shape: no queryParameters, so no server settings at all.
        var factory = factoryWith(null);

        try (var client = factory.buildClient()) {
            var actualSettings = readSettings(client, "http_headers_progress_interval_ms");

            assertThat(actualSettings).isEqualTo(Map.of("http_headers_progress_interval_ms", "100"));
        }
    }

    @Test
    @DisplayName("a cadence in custom_http_params: the field wins on R2DBC, the operator's value stands on v2")
    void operatorSuppliedCadenceIsOverriddenOnlyOnTheR2dbcPath() {
        // Two different rules meeting, both pre-existing. On R2DBC the dedicated field overrides a value present in
        // the chain, exactly as asyncInsertBusyTimeoutMaxMs does — and because the configuration must supply one for
        // the app to start, it always does, so the guard cannot be undercut from custom_http_params. On v2 the field
        // is not applied at all,
        // so the operator's own entry stands, forwarded verbatim like async_insert or max_query_size; singling this
        // one key out for filtering would be the surprising behaviour. Neither reaches the readonly free-form user,
        // whose factory is built without queryParameters (DatabaseAnalyticsModule#buildReadOnlyClient).
        var factory = factoryWith("custom_http_params=http_headers_progress_interval_ms=500");

        var r2dbcSettings = readSettings(factory.build(), "http_headers_progress_interval_ms");
        assertThat(r2dbcSettings)
                .isEqualTo(Map.of("http_headers_progress_interval_ms",
                        String.valueOf(CONFIGURED_PROGRESS_HEADER_CADENCE_MS)));

        try (var client = factory.buildClient()) {
            var v2Settings = readSettings(client, "http_headers_progress_interval_ms");

            assertThat(v2Settings).isEqualTo(Map.of("http_headers_progress_interval_ms", "500"));
        }
    }

    @Test
    @DisplayName("R2DBC: a query outlasting the 100-header budget at ClickHouse's default progress cadence completes")
    void longRunningQuerySurvivesTheApacheHeaderCap() {
        // clickhouse-r2dbc sets send_progress_in_http_headers=1 on every HTTP statement, and the v1 Apache transport
        // caps a response at Http1Config.DEFAULT.getMaxHeaderCount() == 100 with no option to raise it. One block per
        // row keeps the query busy for ~12s, which at ClickHouse's 100ms default cadence emits ~120
        // X-ClickHouse-Progress headers and the response fails to parse ("Maximum header count exceeded", surfaced as a
        // bare ConnectException). httpHeadersProgressIntervalMs throttles the cadence to 3s, so ~4 headers reach the
        // client instead. Drop that default to reproduce. Summing `number` alongside the sleep is what forces the
        // sleep to be evaluated — a bare count() over it is optimised away and returns in milliseconds.
        var factory = factoryWith(null);

        var sum = Mono.usingWhen(
                factory.build().create(),
                connection -> Flux.from(connection.createStatement(
                        "SELECT sum(number + sleepEachRow(0.1)) AS c FROM numbers(120) SETTINGS max_block_size = 1")
                        .execute())
                        .flatMap(result -> result.map((row, _) -> row.get("c", Double.class)))
                        .single(),
                Connection::close)
                .block();

        assertThat(sum).isEqualTo(7140.0d);
    }

    private Stream<Arguments> maxExecutionTimeScenarios() {
        return Stream.of(
                Arguments.of("unset sends none", null, "0"),
                Arguments.of("zero sends none", io.dropwizard.util.Duration.seconds(0), "0"),
                Arguments.of("whole seconds", io.dropwizard.util.Duration.seconds(7), "7"),
                Arguments.of("rounded up to whole seconds", io.dropwizard.util.Duration.milliseconds(1500), "2"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("maxExecutionTimeScenarios")
    @DisplayName("R2DBC connection carries maxExecutionTime as max_execution_time")
    void r2dbcConnectionCarriesTheMaxExecutionTime(String scenario, io.dropwizard.util.Duration maxExecutionTime,
            String expected) {
        var factory = factoryWith(null);
        factory.setMaxExecutionTime(maxExecutionTime);

        var actualSettings = readSettings(factory.build(), "max_execution_time");

        assertThat(actualSettings).isEqualTo(Map.of("max_execution_time", expected));
    }

    @Test
    @DisplayName("R2DBC: maxExecutionTime stops a long statement, and the statement's own limit overrides it")
    void maxExecutionTimeStopsALongStatementUnlessItSetsItsOwn() {
        // ~3s: one block per row, and summing `number` forces the sleep to be evaluated.
        var query = "SELECT sum(number + sleepEachRow(0.1)) AS c FROM numbers(30) SETTINGS max_block_size = 1";
        var factory = factoryWith(null);
        factory.setMaxExecutionTime(io.dropwizard.util.Duration.seconds(1));
        var connectionFactory = factory.build();

        var stopped = Mono.usingWhen(connectionFactory.create(), connection -> sum(connection, query),
                Connection::close);
        var ownLimit = Mono.usingWhen(connectionFactory.create(),
                connection -> sum(connection, query + ", max_execution_time = 60"), Connection::close);

        assertThat(catchThrowable(stopped::block))
                .matches(error -> ClickHouseErrorCodes.hasCode(error, ClickHouseErrorCodes.TIMEOUT_EXCEEDED));
        assertThat(ownLimit.block()).isEqualTo(435.0d);
    }

    private Mono<Double> sum(Connection connection, String query) {
        return Flux.from(connection.createStatement(query).execute())
                .flatMap(result -> result.map((row, _) -> row.get("c", Double.class)))
                .single();
    }

    @Test
    @DisplayName("a bulk JSONEachRow insert completes against the built client")
    void bulkInsertRoundTrip() throws Exception {
        var factory = factoryWith("custom_http_params=async_insert=0,wait_for_async_insert=1");

        try (Client client = factory.buildClient()) {
            client.query("CREATE TABLE IF NOT EXISTS t_factory_it (id UInt64, name String) ENGINE = Memory")
                    .get().close();
            client.query("TRUNCATE TABLE t_factory_it").get().close();

            String body = "{\"id\": 1, \"name\": \"a\"}\n{\"id\": 2, \"name\": \"b\"}\n";
            var settings = new InsertSettings().serverSetting("date_time_input_format", "best_effort");
            try (var response = client.insert(
                    "t_factory_it",
                    new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                    ClickHouseFormat.JSONEachRow,
                    settings).get()) {
                assertThat(response).isNotNull();
            }

            List<GenericRecord> records = client.queryAll("SELECT count() AS c FROM t_factory_it");
            assertThat(records).hasSize(1);
            assertThat(records.getFirst().getLong("c")).isEqualTo(2L);
        }
    }

    @Test
    @DisplayName("the container's config.d/timezone.xml keeps the server on UTC on a non-UTC host")
    void containerTimezoneConfigOverridesANonUtcHost() {
        // The image already defaults to UTC, so only a non-UTC host shows whether the mounted file takes effect.
        try (var container = ClickHouseContainerUtils.newClickHouseContainer(false).withEnv("TZ", "America/New_York")) {
            container.start();

            try (var client = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(container, "default")
                    .buildClient()) {
                var records = client.queryAll("""
                        SELECT serverTimezone() AS tz
                        """);

                assertThat(records.getFirst().getString("tz")).isEqualTo("UTC");
            }
        }
    }

    // Alphanumeric is what existing installs use. Reserved characters cut the host off a URL's user-info part, so the
    // driver fell back to localhost:8123. A percent-escape or '+' was decoded in the URL, so it must now stay literal.
    Stream<Arguments> passwordScenarios() {
        return Stream.of(
                Arguments.of("alphanumeric", ""),
                Arguments.of("URL-reserved characters", "a/b?c#d@e:f%g=h+i"),
                Arguments.of("percent-escapes and plus", "p%40ss+word%2F"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("passwordScenarios")
    @DisplayName("the password connects as-is through both the R2DBC and the v2 client")
    void passwordConnects(String name, String passwordPrefix) {
        var password = passwordPrefix + RandomStringUtils.secure().nextAlphanumeric(8);
        try (var container = ClickHouseContainerUtils.newClickHouseContainer(false).withPassword(password)) {
            container.start();
            var factory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(container, "default");

            var r2dbcUser = Mono.usingWhen(
                    factory.build().create(),
                    connection -> Flux.from(connection.createStatement("SELECT currentUser() AS user").execute())
                            .flatMap(result -> result.map((row, _) -> row.get("user", String.class)))
                            .single(),
                    Connection::close)
                    .block();

            assertThat(r2dbcUser).isEqualTo(container.getUsername());

            try (var client = factory.buildClient()) {
                var v2User = client.queryAll("SELECT currentUser() AS user").getFirst().getString("user");

                assertThat(v2User).isEqualTo(container.getUsername());
            }
        }
    }

    @Test
    @DisplayName("toString leaves the credentials out")
    void toStringLeavesCredentialsOut() {
        var username = RandomStringUtils.secure().nextAlphanumeric(16);
        var password = RandomStringUtils.secure().nextAlphanumeric(16);
        var factory = new DatabaseAnalyticsFactory();
        factory.setUsername(username);
        factory.setPassword(password);

        assertThat(factory.toString()).doesNotContain(username, password);
    }

    private Map<String, String> readSettings(ConnectionFactory connectionFactory, String... names) {
        return readSettings(connectionFactory, List.of(names));
    }

    private Map<String, String> readSettings(ConnectionFactory connectionFactory, Collection<String> names) {
        var inClause = names.stream().map(name -> "'" + name + "'")
                .collect(Collectors.joining(","));
        return Mono.usingWhen(
                connectionFactory.create(),
                connection -> Flux.from(connection.createStatement(
                        "SELECT name, value FROM system.settings WHERE name IN (" + inClause + ")").execute())
                        .flatMap(result -> result.map((row, _) -> Map.entry(
                                row.get("name", String.class), row.get("value", String.class))))
                        .collectMap(Map.Entry::getKey, Map.Entry::getValue),
                Connection::close)
                .block();
    }

    private Map<String, String> readSettings(Client client, String... names) {
        return readSettings(client, List.of(names));
    }

    private Map<String, String> readSettings(Client client, Collection<String> names) {
        // Names come from trusted call-sites in this test; inline to avoid v2 param-binding
        // quirks around Array(String) serialization. We return the *current* value of each
        // requested setting (regardless of whether it matches the server default), so the
        // caller can assert the value seen by ClickHouse for the running query.
        var inClause = names.stream().map(name -> "'" + name + "'")
                .collect(Collectors.joining(","));
        List<GenericRecord> records = client.queryAll(
                "SELECT name, value FROM system.settings WHERE name IN (" + inClause + ")");
        return records.stream().collect(Collectors.toMap(
                r -> r.getString("name"),
                r -> r.getString("value")));
    }
}
