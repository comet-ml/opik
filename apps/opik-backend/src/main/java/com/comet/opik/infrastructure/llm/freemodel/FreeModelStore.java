package com.comet.opik.infrastructure.llm.freemodel;

import com.comet.opik.infrastructure.FreeModelConfig;
import com.comet.opik.infrastructure.auth.OrganizationResolver;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.redis.RedisErrors;
import com.comet.opik.infrastructure.usagelimit.Quota;
import com.comet.opik.utils.AsyncUtils;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.redisson.api.RAtomicLongReactive;
import org.redisson.api.RBucketReactive;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.codec.StringCodec;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * What the free model's daily limit keeps in Redis: the tokens each organization used, and the plan and organization of
 * each workspace, as judges run later and without the caller's credentials. Best effort: a call that fails is logged
 * and reads as nothing known or used, so the free model keeps working.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class FreeModelStore {

    private static final String KEY = "opik:free-model:%s:%s";
    private static final Duration DAY = Duration.ofDays(1);
    /** Longer than a thread can stay open before its judges run, 7 days. */
    private static final Duration WORKSPACE_TTL = Duration.ofDays(8);
    private static final Duration REDIS_TIMEOUT = Duration.ofSeconds(1);

    private final @NonNull @Config("freeModel") FreeModelConfig config;
    private final @NonNull OrganizationResolver organizationResolver;
    private final @NonNull RedissonReactiveClient redisClient;

    // Comet answers with the plan on every authentication, and only a change, or a daily refresh, needs to reach Redis.
    private final Cache<String, Boolean> rememberedPlans = CacheBuilder.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(DAY)
            .build();

    /**
     * Doesn't make the caller wait. Comet tells a free plan apart only by the quotas of its authentication answer, which
     * paid plans don't have.
     */
    public void rememberPlan(String workspaceId, List<Quota> quotas) {
        if (!config.isEnabled() || !config.hasDailyLimit() || StringUtils.isBlank(workspaceId)) {
            return;
        }
        boolean free = CollectionUtils.isNotEmpty(quotas);
        if (Boolean.valueOf(free).equals(rememberedPlans.asMap().put(workspaceId, free))) {
            return;
        }
        var freePlan = bucket("free-plan", workspaceId);
        (free ? freePlan.set("1", WORKSPACE_TTL) : freePlan.delete().then())
                .timeout(REDIS_TIMEOUT)
                .subscribe(
                        __ -> {
                        },
                        error -> {
                            rememberedPlans.invalidate(workspaceId);
                            logFailure(error);
                        });
    }

    boolean isFreePlan(@NonNull String workspaceId) {
        return Boolean.TRUE.equals(bestEffort(bucket("free-plan", workspaceId).isExists()).block());
    }

    /**
     * The workspace's organization: the one given, else the one asked with the credentials in the context if there are
     * any, else the last one known.
     */
    Mono<String> organizationId(@NonNull String workspaceId, String knownOrganizationId) {
        var lastKnown = bucket("organization", workspaceId);
        return bestEffort(organizationResolver.organizationId()
                .contextWrite(ctx -> AsyncUtils.setOrganizationId(ctx.put(RequestContext.WORKSPACE_ID, workspaceId),
                        knownOrganizationId)))
                .flatMap(organizationId -> bestEffort(lastKnown.set(organizationId, WORKSPACE_TTL))
                        .thenReturn(organizationId))
                .switchIfEmpty(Mono.defer(() -> bestEffort(lastKnown.get())));
    }

    /** The tokens used in the current UTC day. */
    long tokensOf(@NonNull String owner) {
        return bestEffort(tokens(owner).get()).defaultIfEmpty(0L).block();
    }

    void addTokens(@NonNull String owner, long tokens) {
        var counter = tokens(owner);
        bestEffort(counter.addAndGet(tokens).then(counter.expire(DAY))).block();
    }

    /** True once a UTC day for each rule. */
    boolean isFirstReport(@NonNull UUID ruleId) {
        return !Boolean.FALSE.equals(
                bestEffort(bucket("limit-reported:" + LocalDate.now(ZoneOffset.UTC), ruleId).setIfAbsent("1", DAY))
                        .block());
    }

    private <T> Mono<T> bestEffort(Mono<T> redisCall) {
        return redisCall.timeout(REDIS_TIMEOUT)
                .onErrorResume(error -> {
                    logFailure(error);
                    return Mono.empty();
                });
    }

    private void logFailure(Throwable error) {
        log.warn("Free model limits could not use Redis, exception '{}'", RedisErrors.type(error),
                RedisErrors.sanitized(error));
    }

    /** The day is in the key, so a counter that failed to get its expiry can't limit the next days. */
    private RAtomicLongReactive tokens(String owner) {
        return redisClient.getAtomicLong(KEY.formatted("tokens:" + LocalDate.now(ZoneOffset.UTC), owner));
    }

    private RBucketReactive<String> bucket(String kind, Object id) {
        return redisClient.getBucket(KEY.formatted(kind, id), StringCodec.INSTANCE);
    }
}
