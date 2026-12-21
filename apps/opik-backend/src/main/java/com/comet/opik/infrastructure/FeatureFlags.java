package com.comet.opik.infrastructure;

import com.comet.opik.api.error.ErrorMessage;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.core.Response;
import lombok.Builder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Utility class for checking feature flags and toggles.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class FeatureFlags {

    private final @NonNull OpikConfiguration config;
    private volatile CustomRatesOrganizations customRatesOrganizations;

    /**
     * Checks if dataset versioning feature is enabled.
     *
     * @return true if dataset versioning is enabled, false otherwise
     */
    public boolean isDatasetVersioningEnabled() {
        return config.getServiceToggles() != null
                && config.getServiceToggles().isDatasetVersioningEnabled();
    }

    /**
     * Checks if automatic annotation queue population is enabled: the score listener, the buffer flush job
     * and the routing consumer all stay dormant while it is off, and the UI hides the automation controls.
     *
     * @return true if annotation queue automation is enabled, false otherwise
     */
    public boolean isAnnotationQueueAutomationEnabled() {
        return config.getServiceToggles() != null
                && config.getServiceToggles().isAnnotationQueueAutomationEnabled();
    }

    /**
     * Checks if dataset versioning feature is enabled and throws ForbiddenException if not.
     *
     * @throws ForbiddenException if dataset versioning is not enabled
     */
    public void checkDatasetVersioningEnabled() {
        if (!isDatasetVersioningEnabled()) {
            log.warn("Dataset versioning feature is disabled, returning 403");
            throw new ForbiddenException("Dataset versioning feature is not enabled");
        }
    }

    public static final String OPIK_CONNECT_UNAVAILABLE = "Opik Connect is temporarily unavailable.";

    public boolean isOpikConnectEnabled() {
        return config.getServiceToggles() != null && config.getServiceToggles().isOpikConnectEnabled();
    }

    /**
     * Each caller picks the status its client acts on: the `opik connect` daemon stops only on 410, and the pairing
     * page reads 404 as an expired link.
     *
     * @throws ClientErrorException with the given status if Opik Connect is off
     */
    public void checkOpikConnectEnabled(@NonNull Response.Status status) {
        if (!isOpikConnectEnabled()) {
            throw opikConnectUnavailable(status);
        }
    }

    public static ClientErrorException opikConnectUnavailable(@NonNull Response.Status status) {
        return new ClientErrorException(Response.status(status)
                .entity(new ErrorMessage(List.of(OPIK_CONNECT_UNAVAILABLE)))
                .build());
    }

    public boolean isGuardrailsValidationsEnabled() {
        return config.getServiceToggles() != null && config.getServiceToggles().isGuardrailsValidationsEnabled();
    }

    /**
     * @throws ForbiddenException if the backend does not run guardrails
     */
    public void checkGuardrailsValidationsEnabled() {
        if (!isGuardrailsValidationsEnabled()) {
            log.warn("Guardrails validation service is disabled, returning 403");
            throw new ForbiddenException("Guardrails validation service is not enabled");
        }
    }

    public boolean isGuardrailsFineTuningEnabled() {
        return config.getServiceToggles() != null && config.getServiceToggles().isGuardrailsFineTuningEnabled();
    }

    /**
     * @throws ForbiddenException if the deployment does not let workspaces fine-tune guardrail models: the models API,
     *                            and the policy rules and checks that name a model
     */
    public void checkGuardrailsFineTuningEnabled() {
        if (!isGuardrailsFineTuningEnabled()) {
            log.warn("Guardrail fine-tuning is disabled, returning 403");
            throw new ForbiddenException("Guardrail fine-tuning is not enabled");
        }
    }

    public boolean isModelPricesEnabled() {
        return config.getServiceToggles() != null && config.getServiceToggles().isModelPricesEnabled();
    }

    /**
     * With custom rates off, saved fields and rates stay stored but price nothing, and the model prices API neither
     * lists nor accepts them.
     */
    public boolean isCustomRatesEnabled(@NonNull String organizationId) {
        var toggles = config.getServiceToggles();
        if (toggles == null || !toggles.isModelPricesEnabled() || !toggles.isCustomRatesEnabled()) {
            return false;
        }
        var organizations = customRatesOrganizations(toggles.getCustomRatesOrganizations());
        return organizations.everyOrganization() || organizations.ids().contains(organizationId);
    }

    // Kept against the string it was parsed from, so a value set later is parsed again rather than served stale.
    private CustomRatesOrganizations customRatesOrganizations(String raw) {
        var parsed = customRatesOrganizations;
        if (parsed == null || !Objects.equals(parsed.raw(), raw)) {
            parsed = CustomRatesOrganizations.builder()
                    .raw(raw)
                    .everyOrganization(StringUtils.isBlank(raw))
                    .ids(Arrays.stream(StringUtils.defaultString(raw).split(","))
                            .map(String::strip)
                            .collect(Collectors.toUnmodifiableSet()))
                    .build();
            customRatesOrganizations = parsed;
        }
        return parsed;
    }

    @Builder(toBuilder = true)
    private record CustomRatesOrganizations(String raw, boolean everyOrganization, @NonNull Set<String> ids) {
    }
}
