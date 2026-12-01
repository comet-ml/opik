package com.comet.opik.infrastructure;

import com.comet.opik.infrastructure.net.AllowedCidrs;
import com.comet.opik.infrastructure.net.DestinationGuard;
import com.comet.opik.infrastructure.redis.RedisStreamCodec;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.dropwizard.util.DataSize;
import io.dropwizard.util.DataSizeUnit;
import io.dropwizard.util.Duration;
import io.dropwizard.validation.MaxDataSize;
import io.dropwizard.validation.MaxDuration;
import io.dropwizard.validation.MinDataSize;
import io.dropwizard.validation.MinDuration;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.redisson.client.codec.Codec;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class WebhookConfig implements StreamConfiguration {

    public static final String PAYLOAD_FIELD = "message";

    @Valid @JsonProperty
    private boolean enabled = false;

    @Valid @NotBlank @JsonProperty
    private String streamName = "webhook-events";

    @Valid @NotBlank @JsonProperty
    private String consumerGroupName = "webhook-consumers";

    @Valid @JsonProperty
    @Min(1) @Max(100) private int consumerBatchSize = 10;

    @Valid @JsonProperty
    @NotNull @MinDuration(value = 100, unit = TimeUnit.MILLISECONDS)
    private Duration poolingInterval = Duration.seconds(1);

    @Valid @JsonProperty
    @NotNull @MinDuration(value = 100, unit = TimeUnit.MILLISECONDS)
    @MaxDuration(value = 20, unit = TimeUnit.SECONDS)
    private Duration longPollingDuration;

    @JsonProperty
    @Min(1) @Max(10) private int maxRetries;

    // Webhook-specific configuration

    @Valid @JsonProperty
    @MinDuration(value = 100, unit = TimeUnit.MILLISECONDS)
    private Duration initialRetryDelay = Duration.milliseconds(500);

    @Valid @JsonProperty
    @MinDuration(value = 1, unit = TimeUnit.SECONDS)
    private Duration maxRetryDelay = Duration.seconds(30);

    @Valid @JsonProperty
    @MinDuration(value = 1, unit = TimeUnit.SECONDS)
    private Duration requestTimeout = Duration.seconds(10);

    @Valid @JsonProperty
    @MinDuration(value = 1, unit = TimeUnit.SECONDS)
    private Duration connectionTimeout = Duration.seconds(5);

    /**
     * Defaults to {@code RELAXED} because self-hosted deployments legitimately point webhooks at
     * internal services; cloud sets {@code STRICT}.
     */
    @Valid @JsonProperty
    @Builder.Default
    @NotNull private DestinationGuard.Mode destinationGuard = DestinationGuard.Mode.RELAXED;

    @JsonProperty
    private AllowedCidrs destinationGuardAllowedCidrs;

    /** Schemes allowed for webhook URLs, checked in strict mode only. */
    @Valid @JsonProperty
    @NotNull private DestinationGuard.Scheme destinationScheme;

    /**
     * Maximum bytes read from a webhook response body; the rest is discarded. The destination is caller-supplied and the
     * body is only logged, so it must not flood the logs or memory.
     */
    @Valid @JsonProperty
    @NotNull @MinDataSize(1)
    @MaxDataSize(value = 64, unit = DataSizeUnit.KIBIBYTES)
    private DataSize responseBodyMaxSize;

    // Debouncing configuration
    @Valid @JsonProperty
    @NotNull private DebouncingConfig debouncing = new DebouncingConfig();

    // Metrics alert job configuration
    @Valid @JsonProperty
    private MetricsConfig metrics = new MetricsConfig();

    @JsonProperty
    @Min(2) private int claimIntervalRatio;

    @Valid @JsonProperty
    @NotNull @MinDuration(value = 1, unit = TimeUnit.MINUTES)
    private Duration pendingMessageDuration;

    @JsonProperty
    @Min(1000) @Max(10_000_000) private int streamMaxLen = 10000;

    @JsonProperty
    @Min(0) @Max(10_000) private int streamTrimLimit = 100;

    // unset when a config file or a builder leaves it out: Jackson builds this class through Lombok's no-args
    // constructor, which skips @Builder.Default values
    public AllowedCidrs getDestinationGuardAllowedCidrs() {
        return Objects.requireNonNullElse(destinationGuardAllowedCidrs, AllowedCidrs.NONE);
    }

    // lazy codec creation to ensure it picks up the configured JsonUtils mapper
    @Override
    @JsonIgnore
    public Codec getCodec() {
        return RedisStreamCodec.JAVA.getCodec();
    }

    /**
     * Configuration for webhook event debouncing and aggregation.
     */
    @Data
    public static class DebouncingConfig {

        @Valid @JsonProperty
        private boolean enabled = true;

        @Valid @JsonProperty
        @MinDuration(value = 1, unit = TimeUnit.SECONDS)
        private Duration windowSize = Duration.seconds(60);

        @Valid @JsonProperty
        @MinDuration(value = 1, unit = TimeUnit.SECONDS)
        private Duration bucketTtl = Duration.minutes(3);

        @Valid @JsonProperty
        @NotNull @MinDuration(value = 1, unit = TimeUnit.SECONDS)
        @MaxDuration(value = 1, unit = TimeUnit.MINUTES)
        private Duration alertJobInterval;

        @Valid @JsonProperty
        @MinDuration(value = 1, unit = TimeUnit.SECONDS)
        private Duration alertJobTimeout = Duration.seconds(4);

        @Valid @JsonProperty
        @MaxDuration(value = 500, unit = TimeUnit.MILLISECONDS)
        private Duration alertJobLockWaitTimeout = Duration.milliseconds(100);

        /** The job must run and finish between a bucket becoming ready and its expiry, or the bucket expires unsent. */
        @JsonIgnore
        @AssertTrue(message = "webhook.debouncing.windowSize plus alertJobInterval plus alertJobTimeout must be less than bucketTtl") public boolean isAlertJobIntervalValid() {
            return windowSize == null || alertJobInterval == null || alertJobTimeout == null || bucketTtl == null
                    || windowSize.toMilliseconds() + alertJobInterval.toMilliseconds()
                            + alertJobTimeout.toMilliseconds() < bucketTtl.toMilliseconds();
        }
    }

    /**
     * Configuration for metrics alert job scheduling.
     */
    @Data
    public static class MetricsConfig {

        @Valid @JsonProperty
        @NotNull @MinDuration(value = 1, unit = TimeUnit.SECONDS)
        private Duration initialDelay = Duration.seconds(300);

        @Valid @JsonProperty
        @NotNull @MinDuration(value = 1, unit = TimeUnit.SECONDS)
        private Duration fixedDelay = Duration.seconds(300);

        @Valid @JsonProperty
        @MinDuration(value = 1, unit = TimeUnit.SECONDS)
        private Duration metricsAlertJobTimeout = Duration.seconds(60);

        @Valid @JsonProperty
        @MaxDuration(value = 10, unit = TimeUnit.SECONDS)
        private Duration metricsAlertJobLockWaitTimeout = Duration.seconds(1);

        // Window used for a threshold config persisted without one, from before the write side validated it.
        // Matches DEFAULT_FEEDBACK_SCORE_CONDITION in the alerts form, so such a config evaluates over the
        // same period an equivalent alert created today would get.
        @Valid @JsonProperty
        @NotNull @MinDuration(value = 1, unit = TimeUnit.SECONDS)
        private Duration defaultAlertWindow = Duration.hours(24);
    }
}
