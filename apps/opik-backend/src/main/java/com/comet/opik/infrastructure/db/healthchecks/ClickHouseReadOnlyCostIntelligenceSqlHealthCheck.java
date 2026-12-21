package com.comet.opik.infrastructure.db.healthchecks;

import com.clickhouse.client.api.Client;
import com.clickhouse.client.api.query.QuerySettings;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import io.dropwizard.util.Duration;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.NonNull;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import static com.comet.opik.infrastructure.db.DatabaseAnalyticsModule.CLICKHOUSE_HEALTH_CHECK_TIMEOUT;
import static com.comet.opik.infrastructure.db.DatabaseAnalyticsModule.READ_ONLY_COST_INTELLIGENCE_SQL_CLICKHOUSE_CLIENT;

/**
 * Probes the Cost Intelligence read-only ClickHouse user (skill reviews) via the v2 HTTP client. Gated on the skill
 * reviews toggle: an installation that never enables it must not be held out of readiness.
 */
@Singleton
public class ClickHouseReadOnlyCostIntelligenceSqlHealthCheck extends AbstractClickHouseHealthCheck {

    private final boolean enabled;

    @Inject
    public ClickHouseReadOnlyCostIntelligenceSqlHealthCheck(
            @NonNull @Named(READ_ONLY_COST_INTELLIGENCE_SQL_CLICKHOUSE_CLIENT) Client costIntelligenceSqlClient,
            @NonNull @Named(CLICKHOUSE_HEALTH_CHECK_TIMEOUT) Duration healthCheckTimeout,
            @NonNull @Config("serviceToggles") ServiceTogglesConfig serviceToggles) {
        super(costIntelligenceSqlClient, healthCheckTimeout, "clickhouse-readonly-cost-intelligence-sql");
        this.enabled = serviceToggles.isSkillReviewsActive();
    }

    @Override
    protected Result check() {
        if (!enabled) {
            return Result.healthy("Skill reviews disabled");
        }
        return super.check();
    }

    /** The account's profile only allows the SQL_ settings per call, so no other setting may be sent. */
    @Override
    protected QuerySettings newQuerySettings() {
        return null;
    }
}
