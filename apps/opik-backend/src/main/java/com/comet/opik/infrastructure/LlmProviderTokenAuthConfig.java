package com.comet.opik.infrastructure;

import com.comet.opik.infrastructure.net.AllowedCidrs;
import com.comet.opik.infrastructure.net.DestinationGuard;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.dropwizard.util.Duration;
import io.dropwizard.validation.MaxDuration;
import io.dropwizard.validation.MinDuration;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.concurrent.TimeUnit;

/**
 * Tuning for dynamic token auth on custom LLM providers (the {@code auth_config} recipes).
 */
@Data
public class LlmProviderTokenAuthConfig {

    /**
     * A cached token is refreshed once its remaining lifetime drops below this fraction of the
     * total lifetime. Proportional rather than absolute so the same default behaves correctly for
     * a 60-second token and a 25-hour one.
     */
    @JsonProperty
    @DecimalMin("0.0") @DecimalMax("0.99") private double refreshFraction = 0.25;

    /**
     * Connect and read timeout for the token fetch call. Capped at one minute: a token endpoint
     * replies in well under that, and a longer fetch holds the single-flight lock while every
     * request waiting on the token stalls. The cap also keeps the value within the int range
     * Jersey takes for its connect and read timeouts.
     */
    @JsonProperty
    @NotNull @MinDuration(value = 1, unit = TimeUnit.MILLISECONDS)
    @MaxDuration(value = 1, unit = TimeUnit.MINUTES)
    private Duration fetchTimeout = Duration
            .seconds(10);

    /**
     * Lease time for the cross-pod single-flight lock around a token fetch, on top of
     * {@code fetchTimeout}: the lease is their sum, so a fetch always ends inside it.
     */
    @JsonProperty
    @NotNull @MinDuration(value = 1, unit = TimeUnit.MILLISECONDS)
    private Duration lockTimeout = Duration.seconds(15);

    @JsonProperty
    @Min(1) @Max(10_000_000) private int maxResponseChars = 1_000_000;

    /**
     * SSRF guard on the token URL: {@code strict} refuses non-HTTPS and private/internal
     * destinations; {@code relaxed} allows internal gateways. Strict by default so a missing
     * override fails loudly instead of exposing the deployment; the self-hosted distributions
     * can ship {@code relaxed} explicitly.
     */
    @JsonProperty
    @NotNull private DestinationGuard.Mode destinationGuard = DestinationGuard.Mode.STRICT;

    /**
     * Private ranges that token URLs may still reach when {@link #destinationGuard} is {@code strict}, for token
     * endpoints behind a private link. Empty by default.
     */
    @JsonProperty
    @NotNull private AllowedCidrs destinationGuardAllowedCidrs = AllowedCidrs.NONE;
}
