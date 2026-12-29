package com.comet.opik.infrastructure.db.healthchecks;

import com.clickhouse.client.api.Client;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import io.dropwizard.util.Duration;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.NonNull;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import static com.comet.opik.infrastructure.db.DatabaseAnalyticsModule.CLICKHOUSE_HEALTH_CHECK_TIMEOUT;
import static com.comet.opik.infrastructure.db.DatabaseAnalyticsModule.READ_ONLY_FREE_FORM_SQL_CLICKHOUSE_CLIENT;

/** Probes the Agent Insights read-only free-form SQL ClickHouse user. */
@Singleton
public class ClickHouseReadOnlyFreeFormSqlHealthCheck extends AbstractReadOnlySqlHealthCheck {

    @Inject
    public ClickHouseReadOnlyFreeFormSqlHealthCheck(
            @NonNull @Named(READ_ONLY_FREE_FORM_SQL_CLICKHOUSE_CLIENT) Client readOnlyClient,
            @NonNull @Named(CLICKHOUSE_HEALTH_CHECK_TIMEOUT) Duration healthCheckTimeout,
            @NonNull @Config("serviceToggles") ServiceTogglesConfig serviceToggles) {
        super(readOnlyClient, healthCheckTimeout, "clickhouse-readonly-freeform-sql",
                serviceToggles.isOllieEnabled(), "Agent Insights queries disabled");
    }
}
