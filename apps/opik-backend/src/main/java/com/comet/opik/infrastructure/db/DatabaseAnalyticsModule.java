package com.comet.opik.infrastructure.db;

import com.clickhouse.client.api.Client;
import com.comet.opik.infrastructure.ClickHouseClientPoolMetrics;
import com.comet.opik.infrastructure.ClickHouseLogAppenderConfig;
import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import com.comet.opik.infrastructure.DatabaseAnalyticsReadOnlyFreeFormSqlConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.log.UserFacingLoggingFactory;
import com.google.inject.Provides;
import io.dropwizard.lifecycle.Managed;
import io.dropwizard.util.Duration;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.instrumentation.r2dbc.v1_0.R2dbcTelemetry;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import ru.vyarus.dropwizard.guice.module.support.DropwizardAwareModule;

public class DatabaseAnalyticsModule extends DropwizardAwareModule<OpikConfiguration> {

    public static final String READ_ONLY_FREE_FORM_SQL_CLICKHOUSE_CLIENT = "readOnlyFreeFormSqlClickHouseClient";
    public static final String READ_ONLY_FREE_FORM_EXTENDED_SQL_CLICKHOUSE_CLIENT = "readOnlyFreeFormExtendedSqlClickHouseClient";
    public static final String READ_ONLY_COST_INTELLIGENCE_SQL_CLICKHOUSE_CLIENT = "readOnlyCostIntelligenceSqlClickHouseClient";
    public static final String CLICKHOUSE_HEALTH_CHECK_TIMEOUT = "clickhouse_health_check_timeout";

    private transient DatabaseAnalyticsFactory databaseAnalyticsFactory;
    private transient ConnectionFactory connectionFactory;
    private transient Client clickHouseClient;
    private transient Client readOnlyFreeFormSqlClickHouseClient;
    private transient Client readOnlyFreeFormExtendedSqlClickHouseClient;
    private transient Client readOnlyCostIntelligenceSqlClickHouseClient;

    @Override
    protected void configure() {
        databaseAnalyticsFactory = configuration().getDatabaseAnalytics();
        connectionFactory = R2dbcTelemetry.create(GlobalOpenTelemetry.get())
                .wrapConnectionFactory(databaseAnalyticsFactory.build(), ConnectionFactoryOptions.builder().build());

        // The client itself is built by getClickHouseClient, so it gets the container's pool metrics.
        environment().lifecycle().manage(new Managed() {
            @Override
            public void stop() {
                if (clickHouseClient != null) {
                    clickHouseClient.close();
                }
            }
        });

        // Read-only client used for Agent Insights freeform SQL. The v2 client connects lazily, so building it is
        // cheap and never contacts ClickHouse until a query runs; the ollieEnabled toggle gates all usage.
        readOnlyFreeFormSqlClickHouseClient = buildReadOnlyClient(
                configuration().getDatabaseAnalyticsReadOnlyFreeFormSql());
        environment().lifecycle().manage(new Managed() {
            @Override
            public void stop() {
                readOnlyFreeFormSqlClickHouseClient.close();
            }
        });

        // Extended free-form SQL account (used for Custom Charts). Built unconditionally for the
        // same reason as the one above — the client connects lazily, so an unused account costs nothing;
        readOnlyFreeFormExtendedSqlClickHouseClient = buildReadOnlyClient(
                configuration().getDatabaseAnalyticsReadOnlyFreeFormExtendedSql());
        environment().lifecycle().manage(new Managed() {
            @Override
            public void stop() {
                readOnlyFreeFormExtendedSqlClickHouseClient.close();
            }
        });

        // Cost Intelligence account (skill reviews). Built unconditionally, like the accounts above.
        readOnlyCostIntelligenceSqlClickHouseClient = buildReadOnlyClient(
                configuration().getDatabaseAnalyticsReadOnlyCostIntelligenceSql());
        environment().lifecycle().manage(new Managed() {
            @Override
            public void stop() {
                readOnlyCostIntelligenceSqlClickHouseClient.close();
            }
        });

        ClickHouseLogAppenderConfig clickHouseLogAppenderConfig = configuration(ClickHouseLogAppenderConfig.class);

        // Initialize the UserFacingRuleLollingFactory
        UserFacingLoggingFactory.init(connectionFactory, clickHouseLogAppenderConfig);
    }

    // Reuse the main analytics connection params (same ClickHouse instance) and only swap in the restricted user's
    // credentials. No queryParameters: the user runs under readonly=1 and would reject per-query server settings.
    private Client buildReadOnlyClient(DatabaseAnalyticsReadOnlyFreeFormSqlConfig readOnlyConfig) {
        var main = configuration().getDatabaseAnalytics();
        var factory = new DatabaseAnalyticsFactory();
        factory.setProtocol(main.getProtocol());
        factory.setHost(main.getHost());
        factory.setPort(main.getPort());
        factory.setDatabaseName(main.getDatabaseName());
        factory.setClientMaxOpenConnections(main.getClientMaxOpenConnections());
        factory.setUsername(readOnlyConfig.getUsername());
        factory.setPassword(readOnlyConfig.getPassword());
        factory.setClientSocketTimeout(readOnlyConfig.getSocketTimeout());
        return factory.buildClient();
    }

    @Provides
    @Singleton
    public ConnectionFactory getConnectionFactory() {
        return connectionFactory;
    }

    @Provides
    @Singleton
    public ClickHouseClientPoolMetrics getClickHouseClientPoolMetrics() {
        return new ClickHouseClientPoolMetrics();
    }

    @Provides
    @Singleton
    public Client getClickHouseClient(ClickHouseClientPoolMetrics poolMetrics) {
        clickHouseClient = databaseAnalyticsFactory.buildClient(poolMetrics);
        return clickHouseClient;
    }

    @Provides
    @Singleton
    @Named(READ_ONLY_FREE_FORM_SQL_CLICKHOUSE_CLIENT)
    public Client getReadOnlyFreeFormSqlClickHouseClient() {
        return readOnlyFreeFormSqlClickHouseClient;
    }

    @Provides
    @Singleton
    @Named(READ_ONLY_FREE_FORM_EXTENDED_SQL_CLICKHOUSE_CLIENT)
    public Client getReadOnlyFreeFormExtendedSqlClickHouseClient() {
        return readOnlyFreeFormExtendedSqlClickHouseClient;
    }

    @Provides
    @Singleton
    @Named(READ_ONLY_COST_INTELLIGENCE_SQL_CLICKHOUSE_CLIENT)
    public Client getReadOnlyCostIntelligenceSqlClickHouseClient() {
        return readOnlyCostIntelligenceSqlClickHouseClient;
    }

    @Provides
    @Singleton
    public IncompleteRowsRetryPolicy getIncompleteRowsRetryPolicy(OpikConfiguration configuration) {
        var retry = configuration.getDatasetVersioning().zeroRowsRetry();
        return new IncompleteRowsRetryPolicy(retry.maxAttempts(),
                retry.minBackoff().toJavaDuration(), retry.maxBackoff().toJavaDuration());
    }

    @Provides
    @Singleton
    @Named("Database Analytics Database Name")
    public String getDatabaseName() {
        return databaseAnalyticsFactory.getDatabaseName();
    }

    @Provides
    @Singleton
    @Named(CLICKHOUSE_HEALTH_CHECK_TIMEOUT)
    public Duration getHealthCheckTimeout() {
        return databaseAnalyticsFactory.getHealthCheckTimeout();
    }

    @Provides
    @Singleton
    public TransactionTemplateAsync getTransactionTemplate(ConnectionFactory connectionFactory) {
        return new TransactionTemplateAsyncImpl(connectionFactory);
    }

}
