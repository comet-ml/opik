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
import static com.comet.opik.infrastructure.db.DatabaseAnalyticsModule.READ_ONLY_COST_INTELLIGENCE_SQL_CLICKHOUSE_CLIENT;

/** Probes the Cost Intelligence read-only ClickHouse user (skill reviews). */
@Singleton
public class ClickHouseReadOnlyCostIntelligenceSqlHealthCheck extends AbstractReadOnlySqlHealthCheck {

    @Inject
    public ClickHouseReadOnlyCostIntelligenceSqlHealthCheck(
            @NonNull @Named(READ_ONLY_COST_INTELLIGENCE_SQL_CLICKHOUSE_CLIENT) Client costIntelligenceSqlClient,
            @NonNull @Named(CLICKHOUSE_HEALTH_CHECK_TIMEOUT) Duration healthCheckTimeout,
            @NonNull @Config("serviceToggles") ServiceTogglesConfig serviceToggles) {
        super(costIntelligenceSqlClient, healthCheckTimeout, "clickhouse-readonly-cost-intelligence-sql",
                serviceToggles.isSkillReviewsActive(), "Skill reviews disabled");
    }
}
