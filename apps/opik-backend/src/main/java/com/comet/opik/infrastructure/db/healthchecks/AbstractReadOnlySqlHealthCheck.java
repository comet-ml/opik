package com.comet.opik.infrastructure.db.healthchecks;

import com.clickhouse.client.api.Client;
import com.clickhouse.client.api.query.QuerySettings;
import io.dropwizard.util.Duration;
import lombok.NonNull;

/**
 * Probes one of the read-only free-form SQL accounts. Healthy without a query while its feature is off: the account
 * is provisioned separately, so an installation that never enables the feature must not be held out of readiness.
 */
abstract class AbstractReadOnlySqlHealthCheck extends AbstractClickHouseHealthCheck {

    private final boolean enabled;
    private final String disabledMessage;

    protected AbstractReadOnlySqlHealthCheck(@NonNull Client client, @NonNull Duration healthCheckTimeout,
            @NonNull String name, boolean enabled, @NonNull String disabledMessage) {
        super(client, healthCheckTimeout, name);
        this.enabled = enabled;
        this.disabledMessage = disabledMessage;
    }

    @Override
    protected Result check() {
        return enabled ? super.check() : Result.healthy(disabledMessage);
    }

    /**
     * The accounts' settings profile rejects every per-call setting but the workspace and project bounds. The
     * caller-side {@code future.get(healthCheckTimeout)} is the deadline.
     */
    @Override
    protected QuerySettings newQuerySettings() {
        return null;
    }
}
