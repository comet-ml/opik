package com.comet.opik.infrastructure;

import com.clickhouse.client.api.Client;
import com.google.common.base.Splitter;
import io.dropwizard.util.Duration;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;

import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

@Data
public class DatabaseAnalyticsFactory {

    /**
     * No credentials in the URL: they are passed as options, so reserved characters in them cannot break it.
     */
    private static final String URL_TEMPLATE = "r2dbc:clickhouse:%s://%s:%d/%s%s";
    private static final String CUSTOM_HTTP_PARAMS_KEY = "custom_http_params";
    private static final String ASYNC_INSERT_BUSY_TIMEOUT_MAX_MS = "async_insert_busy_timeout_max_ms";
    private static final String ASYNC_INSERT_BUSY_TIMEOUT_MIN_MS = "async_insert_busy_timeout_min_ms";
    private static final String ASYNC_INSERT_MAX_DATA_SIZE = "async_insert_max_data_size";
    private static final String HTTP_HEADERS_PROGRESS_INTERVAL_MS = "http_headers_progress_interval_ms";
    private static final String MAX_EXECUTION_TIME = "max_execution_time";
    // The driver's 100-header cap is reached after this many progress intervals; see httpHeadersProgressIntervalMs.
    private static final long PROGRESS_HEADER_BUDGET_INTERVALS = 90;
    // Shared by the @Min bound and the range check in r2dbcOnlyServerSettings(), so the two cannot disagree.
    private static final int MIN_PROGRESS_HEADER_CADENCE_MS = 1;
    private static final String KEY_VALUE_FORMAT = "%s=%s";

    // Split each `&`/`,`-chunk on the FIRST `=` only — values may themselves contain `=`,
    // e.g. `custom_http_params=max_query_size=100000000,async_insert=1`.
    private static final Splitter KV_SPLITTER = Splitter.on('=').trimResults().limit(2);
    private static final Splitter.MapSplitter TOP_LEVEL_SPLITTER = Splitter.on('&')
            .trimResults().omitEmptyStrings().withKeyValueSeparator(KV_SPLITTER);
    private static final Splitter.MapSplitter CUSTOM_HTTP_PARAMS_SPLITTER = Splitter.on(',')
            .trimResults().omitEmptyStrings().withKeyValueSeparator(KV_SPLITTER);

    private @NotNull Protocol protocol;
    private @NotBlank String host;
    private int port;
    @ToString.Exclude
    private @NotBlank String username;
    @ToString.Exclude
    private @NotNull String password;
    private @NotBlank String databaseName;
    private String queryParameters;

    /**
     * Optional override (ms) for {@code async_insert_busy_timeout_max_ms}. When set it is applied to the
     * {@code custom_http_params} chain — overriding a present value, or added when absent; when unset the
     * {@code queryParameters} / ClickHouse-server value is left untouched. With
     * {@code async_insert_use_adaptive_busy_timeout=1} this is the ceiling of the adaptive buffer window.
     */
    private @Min(1) Integer asyncInsertBusyTimeoutMaxMs;

    /**
     * Optional override (ms) for {@code async_insert_busy_timeout_min_ms} — the floor of the adaptive buffer window.
     * Same semantics as {@link #asyncInsertBusyTimeoutMaxMs}.
     */
    private @Min(1) Integer asyncInsertBusyTimeoutMinMs;

    /**
     * Optional override (bytes) for {@code async_insert_max_data_size} — the buffered size that forces an async-insert
     * flush. Same semantics as {@link #asyncInsertBusyTimeoutMaxMs}. Larger values yield fewer, larger parts under high
     * ingestion at the cost of more buffer memory.
     */
    private @Min(1) Long asyncInsertMaxDataSize;

    /**
     * Cadence (ms) for {@code http_headers_progress_interval_ms}, the server-side throttle on
     * {@code X-ClickHouse-Progress} response headers. <em>This field</em> is applied to {@link #build()} only — which
     * is not the same as the setting never reaching {@link #buildClient()}, since a cadence an operator puts in
     * {@code custom_http_params} is forwarded there wholesale like every other entry. On the R2DBC path the field
     * overrides the chain, so the guard cannot be undercut from {@code custom_http_params}.
     *
     * <p>{@link #build()} returns the R2DBC connection factory, and clickhouse-r2dbc sets
     * {@code send_progress_in_http_headers=1} on every HTTP statement unconditionally
     * ({@code ClickHouseConnection#createStatement}). It appends that setting <em>after</em>
     * {@code custom_http_params}, and ClickHouse applies duplicate query-string settings in order, so the chain below
     * cannot switch the progress headers off — only change how often they are emitted. Meanwhile the v1 Apache
     * transport builds its connection manager with {@code Http1Config.DEFAULT.getMaxHeaderCount() == 100} and offers no
     * option to raise it, so at ClickHouse's 100ms default cadence any query running past ~10s overflows the cap and
     * the response fails to parse — reported as an {@code IOException} that the driver rethrows as a bare
     * {@code ConnectException}, which is how it reaches dashboards as a connectivity failure (OPIK-8628).
     *
     * <p>Kept in milliseconds rather than a {@link Duration} to match the ClickHouse setting it carries, and bounded on
     * both sides. The ceiling is the driver's 30s {@code socket_timeout}: the progress headers are what keep the socket
     * producing bytes during a long query, so a cadence near it trades this bug for read timeouts — {@link Max} leaves
     * a 3x margin. The floor is the query duration a deployment must survive, since the 100-header budget is reached
     * at {@code interval x 90}: 3s covers 270s, against a 106.7s worst case observed during the incident window.
     *
     * <p>A primitive with no initializer: the default lives once, in {@code config.yml}, so there is a single place to
     * read and change it, and {@link Min} then makes a configuration that supplies nothing fail at startup — an absent
     * key leaves 0, which is out of range — rather than silently reinstating the ClickHouse default.
     */
    private @Min(MIN_PROGRESS_HEADER_CADENCE_MS) @Max(10_000) int httpHeadersProgressIntervalMs;

    /**
     * Time limit for every statement of {@link #build()}, sent as {@code max_execution_time} rounded up to whole
     * seconds; {@code 0s} sends nothing and leaves the ClickHouse user's or server's limit. Cancelling a request does
     * not stop its query, since the driver keeps its HTTP request open, so this is what stops a read the proxy in front
     * of the backend has given up on. A statement with its own {@code max_execution_time} in {@code SETTINGS} overrides
     * it, which is how the reads that run long by design keep their own limit.
     */
    private @NotNull Duration maxExecutionTime;

    private Duration healthCheckTimeout = Duration.seconds(1);

    // Optional socket timeout, applied in buildClient() only when set (null = library default of 0/no timeout).
    private Duration clientSocketTimeout;

    /**
     * Size of the v2 client's connection pool, which every JSONEachRow bulk insert and v2 query leases from for the
     * whole request, so it caps how many of them one backend instance runs at once. Unlike {@code max_open_connections}
     * in {@code queryParameters}, which only reaches the R2DBC driver.
     *
     * <p>A primitive with no initializer, like {@link #httpHeadersProgressIntervalMs}: the default lives in
     * {@code config.yml}, a missing key fails {@link Min} at startup, and {@link Max} stops a mistyped value from
     * opening that many connections from every instance. A factory built in code is not validated, so it must set it:
     * httpclient5 ignores a pool size below 1 and falls back to its own default of 5.
     */
    private @Min(1) @Max(100) int clientMaxOpenConnections;

    /**
     * Gates the {@code clickhouse-cluster} health check. Off for single-shard / non-Distributed
     * deployments; on only for the Distributed (Hyperscale) topology where the cluster definition
     * must be visible from every node.
     */
    private boolean clusterHealthCheckEnabled;

    /**
     * Gates the {@code clickhouse-cold-storage-disk} health check. Off for deployments without tier
     * storage (OSS Docker); on only once the {@code cold_s3} S3 disk is activated.
     */
    private boolean coldStorageDiskHealthCheckEnabled;

    /**
     * A limit above the progress-header budget would let a long query fail to parse before ClickHouse stops it, which
     * reaches callers as a connectivity error instead of a timeout.
     */
    @AssertTrue(message = "databaseAnalytics.maxExecutionTime must not be above httpHeadersProgressIntervalMs x 90") public boolean isMaxExecutionTimeWithinProgressHeaderBudget() {
        return maxExecutionTimeSeconds() * 1000 <= (long) httpHeadersProgressIntervalMs
                * PROGRESS_HEADER_BUDGET_INTERVALS;
    }

    private long maxExecutionTimeSeconds() {
        return maxExecutionTime == null ? 0 : Math.ceilDiv(maxExecutionTime.toMilliseconds(), 1000);
    }

    public ConnectionFactory build() {
        var queryParametersOverrides = getQueryParametersOverrides(queryParameters, r2dbcOnlyServerSettings());
        var options = queryParametersOverrides == null ? "" : "?%s".formatted(queryParametersOverrides);
        var url = URL_TEMPLATE.formatted(protocol.getValue(), host, port, databaseName, options);
        return ConnectionFactories.get(ConnectionFactoryOptions.parse(url).mutate()
                .option(ConnectionFactoryOptions.USER, username)
                .option(ConnectionFactoryOptions.PASSWORD, password)
                .build());
    }

    /**
     * Builds the ClickHouse V2 HTTP {@link Client} used by bulk-insert paths
     * (see {@code ExperimentAggregatesDAO.insertExperimentItemAggregates}).
     *
     * <p>Credentials, host, port, database and {@code queryParameters} mirror {@link #build()}
     * so the two clients share a single source of truth. Only the {@code custom_http_params} server settings in
     * {@code queryParameters} reach this client, through {@link Client.Builder#serverSetting(String, String)}; its
     * top-level driver options (e.g. {@code compress=1}, {@code max_open_connections}) are R2DBC's and are not applied
     * here. The connection pool and timeouts come from the dedicated fields ({@link #clientMaxOpenConnections},
     * {@link #clientSocketTimeout}) and otherwise stay at library defaults.
     */
    public Client buildClient() {
        return newClientBuilder().build();
    }

    /**
     * Same as {@link #buildClient()}, and binds the client's connection pool gauges to {@code poolMetrics}.
     */
    public Client buildClient(@NonNull ClickHouseClientPoolMetrics poolMetrics) {
        return newClientBuilder()
                .registerClientMetrics(poolMetrics.getRegistry(), ClickHouseClientPoolMetrics.GROUP_NAME)
                .build();
    }

    private Client.Builder newClientBuilder() {
        var builder = new Client.Builder()
                .addEndpoint("%s://%s:%d/".formatted(protocol.getValue(), host, port))
                .setUsername(username)
                .setPassword(password)
                .setDefaultDatabase(databaseName)
                .compressClientRequest(true)
                .compressServerResponse(true)
                // Truly non-blocking: without this, Client.query() runs the HTTP round-trip
                // synchronously on the calling thread and returns an already-completed future,
                // defeating Mono.fromFuture(). With async on, work runs on the v2 client's
                // executor and the future genuinely defers until the response is back.
                .useAsyncRequests(true);

        // Only server settings (custom_http_params content) are forwarded to the v2 client.
        // Top-level driver options (compress=1, health_check_interval, auto_discovery, failover)
        // are R2DBC-specific and do not translate to the v2 driver surface; connection pool,
        // timeouts and compression are owned by the v2 Client.Builder methods above. Values
        // are still returned by parseQueryParameters() for tests/observability.
        // No r2dbcOnlyServerSettings() here: the progress-header guard is specific to the v1/R2DBC driver, and
        // DatabaseAnalyticsModule#buildReadOnlyClient builds a bare factory whose user runs under readonly=1 with a
        // two-setting allowlist — any other per-query setting change is rejected outright. That is about the *field*;
        // custom_http_params is still forwarded wholesale, so a cadence an operator writes there reaches this client
        // like any other entry. Deliberate: it is their explicit instruction, filtering one key would be inconsistent
        // with every other setting, and the readonly factory is built without queryParameters so it cannot be hit.
        var parsed = parseQueryParameters(getQueryParametersOverrides(queryParameters, Map.of()));
        parsed.serverSettings().forEach(builder::serverSetting);

        if (clientSocketTimeout != null) {
            builder.setSocketTimeout(clientSocketTimeout.toMilliseconds(), ChronoUnit.MILLIS);
        }

        return builder.setMaxConnections(clientMaxOpenConnections);
    }

    /**
     * Returns {@code queryParameters} with every set {@link #configurableServerSettings() override}, plus
     * {@code pathServerSettings}, applied to {@code custom_http_params} — overriding a present value, or added when
     * absent (including when {@code queryParameters} is blank). Returned unchanged when neither contributes anything.
     *
     * @param pathServerSettings settings that apply to only one of {@link #build()} / {@link #buildClient()}, rather
     *                           than to both as the config fields do.
     */
    private String getQueryParametersOverrides(String queryParameters, Map<String, String> pathServerSettings) {
        var overrides = configurableServerSettings();
        overrides.putAll(pathServerSettings);
        if (overrides.isEmpty()) {
            return queryParameters;
        }
        var parsed = parseQueryParameters(queryParameters);
        var serverSettings = new LinkedHashMap<>(parsed.serverSettings());
        serverSettings.putAll(overrides);
        return serialize(parsed.driverOptions(), serverSettings);
    }

    /**
     * Server settings from dedicated config fields, included when the field is set. Each is applied to
     * {@code custom_http_params} by {@link #getQueryParametersOverrides(String, Map)} — overriding a present value, or
     * added when absent — so an unset field leaves the {@code queryParameters} / ClickHouse-server value untouched.
     * These apply to both {@link #build()} and {@link #buildClient()}.
     */
    private Map<String, String> configurableServerSettings() {
        var overrides = new LinkedHashMap<String, String>();
        if (asyncInsertBusyTimeoutMaxMs != null) {
            overrides.put(ASYNC_INSERT_BUSY_TIMEOUT_MAX_MS, String.valueOf(asyncInsertBusyTimeoutMaxMs));
        }
        if (asyncInsertBusyTimeoutMinMs != null) {
            overrides.put(ASYNC_INSERT_BUSY_TIMEOUT_MIN_MS, String.valueOf(asyncInsertBusyTimeoutMinMs));
        }
        if (asyncInsertMaxDataSize != null) {
            overrides.put(ASYNC_INSERT_MAX_DATA_SIZE, String.valueOf(asyncInsertMaxDataSize));
        }
        return overrides;
    }

    /**
     * Settings applied to {@link #build()} only. The time limit is here because the v2 client carries bulk inserts and
     * the read-only factory's user may not change it per query. The progress-header guard belongs here rather than in
     * {@link #configurableServerSettings()} for two independent reasons: the defect it guards is clickhouse-r2dbc's
     * alone — the v2 client never sets {@code send_progress_in_http_headers} — and
     * {@code DatabaseAnalyticsModule#buildReadOnlyClient} builds a bare factory for a user running under
     * {@code readonly=1} whose profile allows exactly two settings to change per query, so sending it there fails
     * every read that user makes.
     *
     * <p>Omitted when out of range. A factory built in code rather than bound from config never goes through
     * validation, so it carries the primitive's 0. Sending a value that {@link Min} would reject overrides the
     * server's own cadence with "no throttle"; omitting it leaves that cadence in place. ClickHouse accepts 0, so the
     * two are indistinguishable on a default server — but they stop being so the moment a deployment sets this in a
     * settings profile, and an unconfigured factory has no business speaking for one.
     */
    private Map<String, String> r2dbcOnlyServerSettings() {
        var settings = new LinkedHashMap<String, String>();
        if (httpHeadersProgressIntervalMs >= MIN_PROGRESS_HEADER_CADENCE_MS) {
            settings.put(HTTP_HEADERS_PROGRESS_INTERVAL_MS, String.valueOf(httpHeadersProgressIntervalMs));
        }
        // ClickHouse reads an explicit 0 as unlimited, overriding the user's or server's own limit.
        if (maxExecutionTimeSeconds() > 0) {
            settings.put(MAX_EXECUTION_TIME, String.valueOf(maxExecutionTimeSeconds()));
        }
        return settings;
    }

    private String serialize(Map<String, String> driverOptions, Map<String, String> serverSettings) {
        var topLevel = driverOptions.entrySet().stream()
                .map(this::formatEntry)
                .collect(Collectors.toCollection(ArrayList::new));
        if (!serverSettings.isEmpty()) {
            var customHttpParams = serverSettings.entrySet().stream()
                    .map(this::formatEntry)
                    .collect(Collectors.joining(","));
            topLevel.add(formatEntry(CUSTOM_HTTP_PARAMS_KEY, customHttpParams));
        }
        return String.join("&", topLevel);
    }

    private String formatEntry(Map.Entry<String, String> entry) {
        return formatEntry(entry.getKey(), entry.getValue());
    }

    private String formatEntry(String key, String value) {
        return KEY_VALUE_FORMAT.formatted(key, value);
    }

    /**
     * Split a {@code queryParameters} string into two maps:
     * <ul>
     *   <li>{@code driverOptions} — top-level {@code &}-separated entries, intended for
     *       {@link Client.Builder#setOption(String, String)}.</li>
     *   <li>{@code serverSettings} — contents of {@code custom_http_params=...}, which is a
     *       comma-separated list of ClickHouse server settings (destined for
     *       {@link Client.Builder#serverSetting(String, String)}).</li>
     * </ul>
     */
    static ParsedQueryParameters parseQueryParameters(String queryParameters) {
        if (StringUtils.isBlank(queryParameters)) {
            return new ParsedQueryParameters(Map.of(), Map.of());
        }
        Map<String, String> driverOptions = new LinkedHashMap<>();
        Map<String, String> serverSettings = new LinkedHashMap<>();
        TOP_LEVEL_SPLITTER.split(queryParameters).forEach((key, value) -> {
            if (CUSTOM_HTTP_PARAMS_KEY.equals(key)) {
                serverSettings.putAll(CUSTOM_HTTP_PARAMS_SPLITTER.split(value));
                return;
            }
            driverOptions.put(key, value);
        });
        return new ParsedQueryParameters(driverOptions, serverSettings);
    }

    record ParsedQueryParameters(Map<String, String> driverOptions, Map<String, String> serverSettings) {
    }

    @RequiredArgsConstructor
    @Getter
    public enum Protocol {
        HTTP("http"),
        HTTPS("https"),
        ;

        private final String value;
    }
}
