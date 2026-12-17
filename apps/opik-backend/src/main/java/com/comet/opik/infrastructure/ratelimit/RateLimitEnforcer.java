package com.comet.opik.infrastructure.ratelimit;

import com.comet.opik.infrastructure.RateLimitConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import jakarta.inject.Provider;
import jakarta.ws.rs.ClientErrorException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.core5.http.HttpStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.function.Tuple3;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.comet.opik.infrastructure.RateLimitConfig.LimitConfig;

/**
 * Charges events to the request's rate limit buckets and puts the limit headers in the request context, for
 * {@link RateLimitInterceptor} and for the OTLP gRPC endpoint, which can't carry {@link RateLimited}.
 */
@Slf4j
@RequiredArgsConstructor
public class RateLimitEnforcer {

    private static final String KEY = "rate-limit:%s-%s";

    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull Provider<RateLimitService> rateLimitService;
    private final @NonNull RateLimitConfig rateLimitConfig;

    /**
     * Charges the events to the workspace and the caller's general buckets, as {@link RateLimited} does by default.
     * A 429 carries the limit headers, among them {@link RequestContext#RATE_LIMIT_RESET}, in the request context.
     */
    public void enforce(long events) {
        if (!rateLimitConfig.isEnabled()) {
            return;
        }
        var limits = defaultLimits(true, true);
        verify(events, limits);
        setLimitHeaders(limits, null);
    }

    /**
     * An OTLP export is a generated protobuf class, so it can't be a {@link RateEventContainer}: it charges its spans,
     * as a span batch does.
     */
    public static long countSpans(@NonNull ExportTraceServiceRequest traceRequest) {
        return traceRequest.getResourceSpansList().stream()
                .flatMap(resourceSpans -> resourceSpans.getScopeSpansList().stream())
                .mapToLong(scopeSpans -> scopeSpans.getSpansCount())
                .sum();
    }

    Map<String, LimitConfig> defaultLimits(boolean workspace, boolean userGeneral) {
        Map<String, LimitConfig> limits = new HashMap<>();
        if (workspace) {
            LimitConfig workspaceLimit = getLimitOrDefault(requestContext.get().getWorkspaceId(),
                    rateLimitConfig.getWorkspaceLimit());
            limits.put(KEY.formatted(RateLimited.WORKSPACE_EVENTS, requestContext.get().getWorkspaceId()),
                    workspaceLimit);
        }
        if (userGeneral) {
            limits.put(KEY.formatted(RateLimited.GENERAL_EVENTS, getRateLimitPrincipal()),
                    rateLimitConfig.getGeneralLimit());
        }
        return limits;
    }

    /**
     * Api key is not present in CIPX device token auth flow.
     * Rate limiting should be bucketed by device id in that case.
     */
    private String getRateLimitPrincipal() {
        String cipxDeviceId = requestContext.get().getCipxDeviceId();
        if (StringUtils.isNoneBlank(cipxDeviceId)) {
            return cipxDeviceId;
        }
        return apiKeyDigest();
    }

    /**
     * Bucket names carry a SHA-256 digest of the caller's credential: equal credentials still share a bucket.
     * A caller without one keeps the bucket it had before.
     */
    String apiKeyDigest() {
        String apiKey = requestContext.get().getApiKey();
        return apiKey == null ? null : DigestUtils.sha256Hex(apiKey);
    }

    private LimitConfig getLimitOrDefault(String bucket, LimitConfig defaultLimit) {
        return Optional.ofNullable(rateLimitConfig.getCustomLimits())
                .map(limitConfigs -> limitConfigs.get(bucket))
                .orElse(defaultLimit);
    }

    void verify(long events, Map<String, LimitConfig> limitConfigs) {

        // Check if the rate limit is exceeded
        limitConfigs.forEach((bucket, limitConfig) -> {
            Boolean limitExceeded = rateLimitService.get()
                    .isLimitExceeded(events, bucket, limitConfig)
                    .block();

            if (Boolean.TRUE.equals(limitExceeded)) {
                setLimitHeaders(limitConfigs, limitConfig);
                throw new ClientErrorException("Too Many Requests: %s".formatted(limitConfig.errorMessage()),
                        HttpStatus.SC_TOO_MANY_REQUESTS);
            }
        });
    }

    void setLimitHeaders(Map<String, LimitConfig> limitConfigs, LimitConfig limitExceededConfig) {

        List<Tuple3<Long, Long, LimitConfig>> limits = Flux.fromIterable(limitConfigs.entrySet())
                .flatMap(entry -> Mono.zip(
                        rateLimitService.get().getRemainingTTL(entry.getKey(), entry.getValue()),
                        rateLimitService.get().availableEvents(entry.getKey(), entry.getValue()),
                        Mono.just(entry.getValue())))
                .collectList()
                .block();

        limits.forEach(tuple -> {
            var ttl = tuple.getT1();
            var remainingLimit = tuple.getT2();
            var limitConfig = tuple.getT3();

            Optional.ofNullable(limitExceededConfig)
                    .filter(config -> config.equals(limitConfig))
                    .ifPresent(config -> requestContext.get().getHeaders()
                            .put(RequestContext.RATE_LIMIT_RESET,
                                    List.of(String.valueOf(Math.max(Duration.ofMillis(ttl).toSeconds(), 1)))));

            requestContext.get().getHeaders().put(RequestContext.LIMIT.formatted(limitConfig.headerName()),
                    List.of(limitConfig.userFacingBucketName()));

            try {
                requestContext.get().getHeaders().put(
                        RequestContext.LIMIT_REMAINING_TTL.formatted(limitConfig.headerName()),
                        List.of("" + ttl));

                requestContext.get().getHeaders().put(
                        RequestContext.REMAINING_LIMIT.formatted(limitConfig.headerName()),
                        List.of("" + remainingLimit));

            } catch (Exception e) {
                log.error("Error setting rate limit headers", e);
            }
        });
    }
}
