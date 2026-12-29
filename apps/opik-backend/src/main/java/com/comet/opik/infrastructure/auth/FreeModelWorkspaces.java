package com.comet.opik.infrastructure.auth;

import com.comet.opik.infrastructure.FreeModelConfig;
import com.comet.opik.infrastructure.redis.RedisErrors;
import com.comet.opik.infrastructure.usagelimit.Quota;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.redisson.api.RBucketReactive;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.codec.StringCodec;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.time.Duration;
import java.util.List;

/**
 * Remembers the plan and the organization of each workspace for the free model's daily limits, as judges run later and
 * without the caller's credentials. Best effort: a failure is logged, and reads as not known.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class FreeModelWorkspaces {

    private static final String FREE_PLAN_KEY = "opik:free-model:free-plan:%s";
    private static final String ORGANIZATION_KEY = "opik:free-model:organization:%s";
    private static final String FREE = "1";
    /** Longer than a thread can stay open before its judges run, 7 days. */
    private static final Duration KEPT_FOR = Duration.ofDays(8);
    private static final Duration REDIS_TIMEOUT = Duration.ofSeconds(1);

    private final @NonNull @Config("freeModel") FreeModelConfig config;
    private final @NonNull OrganizationResolver organizationResolver;
    private final @NonNull RedissonReactiveClient redisClient;

    /** Comet tells a free plan apart only by the quotas of its authentication answer, which paid plans don't have. */
    void rememberPlan(@NonNull String workspaceId, List<Quota> quotas) {
        if (!config.isEnabled() || !config.hasDailyLimit()) {
            return;
        }
        var bucket = bucket(FREE_PLAN_KEY, workspaceId);
        var save = CollectionUtils.isEmpty(quotas) ? bucket.delete().then() : bucket.set(FREE, KEPT_FOR);
        save.timeout(REDIS_TIMEOUT)
                .onErrorResume(error -> {
                    // Debug, as this runs on every authentication. A read that fails warns.
                    log.debug("Could not save the plan, workspaceId '{}', exception '{}'", workspaceId,
                            RedisErrors.type(error), RedisErrors.sanitized(error));
                    return Mono.empty();
                })
                .block();
    }

    /** False when the plan isn't known. */
    public boolean isFreePlan(@NonNull String workspaceId) {
        return Boolean.TRUE.equals(bestEffort(workspaceId, bucket(FREE_PLAN_KEY, workspaceId).isExists()).block());
    }

    /**
     * The workspace's organization, asked with the credentials in the context if there are any, or the last one known.
     * Empty when it isn't known.
     */
    public Mono<String> organizationId(@NonNull String workspaceId) {
        var lastKnown = bucket(ORGANIZATION_KEY, workspaceId);
        return organizationResolver.organizationId()
                .contextWrite(ctx -> ctx.put(RequestContext.WORKSPACE_ID, workspaceId))
                .flatMap(organizationId -> bestEffort(workspaceId, lastKnown.set(organizationId, KEPT_FOR))
                        .thenReturn(organizationId))
                .switchIfEmpty(Mono.defer(() -> bestEffort(workspaceId, lastKnown.get())));
    }

    private <T> Mono<T> bestEffort(String workspaceId, Mono<T> redisCall) {
        return redisCall.timeout(REDIS_TIMEOUT)
                .onErrorResume(error -> {
                    log.warn("Could not reach the free model's workspace data, workspaceId '{}', exception '{}'",
                            workspaceId, RedisErrors.type(error), RedisErrors.sanitized(error));
                    return Mono.empty();
                });
    }

    private RBucketReactive<String> bucket(String key, String workspaceId) {
        return redisClient.getBucket(key.formatted(workspaceId), StringCodec.INSTANCE);
    }
}
