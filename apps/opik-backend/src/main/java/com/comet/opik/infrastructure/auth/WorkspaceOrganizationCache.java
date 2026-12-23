package com.comet.opik.infrastructure.auth;

import com.comet.opik.infrastructure.redis.RedisErrors;
import lombok.Builder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.redisson.api.RBucketReactive;
import org.redisson.api.RMapReactive;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.codec.StringCodec;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * The organization Comet last reported for each workspace, shared by all Opik instances through Redis.
 * <p>
 * One Redis hash per workspace, under {@code opik:workspace-organization:<workspaceId>}:
 * <ul>
 * <li>{@code organizationId}: the organization, or an empty string when the workspace has none.</li>
 * <li>{@code refreshAfter}: epoch millis after which Comet is asked again. Set to now + {@code freshFor}
 * ({@code authentication.organizationCacheTTL}, 10m by default) on every answer from Comet, and to now +
 * {@code retryAfterFailure} ({@code authentication.organizationCacheRetryAfterFailure}, 30s by default) when
 * Comet fails.</li>
 * </ul>
 * The whole key expires {@code keptFor} ({@code authentication.organizationCacheStaleTTL}, 60m by default) after the
 * last answer from Comet.
 * <p>
 * When Comet itself fails for a workspace with no such hash, {@code opik:workspace-organization-failed:<workspaceId>}
 * holds the epoch millis after which Comet is asked again, and expires then, at the latest after {@code keptFor}. Any
 * answer from Comet removes it.
 * <p>
 * While one request asks Comet for a workspace, {@code opik:workspace-organization-lookup:<workspaceId>} is set, so the
 * requests of every Opik instance serve the stale answer, or wait for that request's, instead of each asking Comet
 * too. That request deletes it when done; it expires after {@code retryAfterFailure} in case the request never
 * finishes. The waiting requests check for its answer every {@code lookupPollInterval}
 * ({@code authentication.organizationLookupPollInterval}, 50ms by default).
 */
@Slf4j
@RequiredArgsConstructor
class WorkspaceOrganizationCache {

    private static final String KEY_FORMAT = "opik:workspace-organization:%s";
    private static final String FAILED_KEY_FORMAT = "opik:workspace-organization-failed:%s";
    private static final String LOOKUP_KEY_FORMAT = "opik:workspace-organization-lookup:%s";
    private static final String ORGANIZATION_ID = "organizationId";
    private static final String REFRESH_AFTER = "refreshAfter";

    @Builder(toBuilder = true)
    record Entry(String organizationId, @NonNull Instant refreshAfter) {
        boolean isFresh(@NonNull Instant now) {
            return now.isBefore(refreshAfter);
        }
    }

    private final @NonNull RedissonReactiveClient redisClient;
    private final @NonNull Duration freshFor;
    private final @NonNull Duration keptFor;
    private final @NonNull Duration retryAfterFailure;
    private final @NonNull Duration lookupPollInterval;
    private final @NonNull Clock clock;

    Mono<Entry> find(@NonNull String workspaceId) {
        return map(workspaceId).readAllMap()
                .filter(fields -> fields.containsKey(REFRESH_AFTER))
                .map(fields -> Entry.builder()
                        .organizationId(StringUtils.trimToNull(fields.get(ORGANIZATION_ID)))
                        .refreshAfter(Instant.ofEpochMilli(Long.parseLong(fields.get(REFRESH_AFTER))))
                        .build());
    }

    Mono<String> organizationId(@NonNull String workspaceId) {
        return find(workspaceId)
                .mapNotNull(Entry::organizationId)
                .doOnError(error -> log.warn("Could not read the cached organization, workspace '{}', exception '{}'",
                        workspaceId, RedisErrors.type(error), RedisErrors.sanitized(error)));
    }

    Mono<Void> save(@NonNull String workspaceId, String organizationId) {
        var map = map(workspaceId);
        return map.putAll(Map.of(
                ORGANIZATION_ID, StringUtils.defaultString(organizationId),
                REFRESH_AFTER, String.valueOf(now().plus(freshFor).toEpochMilli())))
                .then(map.expire(keptFor))
                .then(failed(workspaceId).delete())
                .then();
    }

    /**
     * Moves only the refresh time: the expiry stays where the last answer from Comet put it, so a stale copy is never
     * kept for longer than {@code keptFor} while Comet keeps failing. With no entry, the failure goes under a key of
     * its own, so it can never overwrite an answer from Comet nor be read back as one. That key never outlives
     * {@code keptFor}: one set while another pod saves an answer would otherwise outlive that answer, and then hide
     * the workspace's organization until it expires.
     */
    Mono<Void> retryLater(@NonNull String workspaceId) {
        var window = ObjectUtils.min(retryAfterFailure, keptFor);
        var retryAfter = String.valueOf(now().plus(window).toEpochMilli());
        return map(workspaceId).fastPutIfExists(REFRESH_AFTER, retryAfter)
                .flatMap(moved -> moved ? Mono.<Void>empty() : failed(workspaceId).set(retryAfter, window))
                .then();
    }

    Mono<Void> refreshLater(@NonNull String workspaceId) {
        var retryAfter = String.valueOf(now().plus(retryAfterFailure).toEpochMilli());
        return map(workspaceId).fastPutIfExists(REFRESH_AFTER, retryAfter).then();
    }

    Mono<Boolean> failedRecently(@NonNull String workspaceId) {
        return failed(workspaceId).get()
                .map(retryAfter -> now().isBefore(Instant.ofEpochMilli(Long.parseLong(retryAfter))))
                .defaultIfEmpty(false);
    }

    /** True for the one request that gets to ask Comet for the workspace, until it calls {@link #endLookup}. */
    Mono<Boolean> startLookup(@NonNull String workspaceId) {
        return lookup(workspaceId).setIfAbsent(String.valueOf(now().toEpochMilli()), retryAfterFailure);
    }

    /** The entry the running lookup saved, or empty once that lookup ended without saving one. */
    Mono<Entry> awaitLookup(@NonNull String workspaceId) {
        return Mono.delay(lookupPollInterval)
                .then(find(workspaceId))
                .switchIfEmpty(Mono.defer(() -> lookup(workspaceId).isExists()
                        .flatMap(running -> running ? awaitLookup(workspaceId) : Mono.empty())));
    }

    Mono<Void> endLookup(@NonNull String workspaceId) {
        return lookup(workspaceId).delete().then();
    }

    Instant now() {
        return clock.instant();
    }

    private RMapReactive<String, String> map(String workspaceId) {
        return redisClient.getMap(KEY_FORMAT.formatted(workspaceId), StringCodec.INSTANCE);
    }

    private RBucketReactive<String> failed(String workspaceId) {
        return redisClient.getBucket(FAILED_KEY_FORMAT.formatted(workspaceId), StringCodec.INSTANCE);
    }

    private RBucketReactive<String> lookup(String workspaceId) {
        return redisClient.getBucket(LOOKUP_KEY_FORMAT.formatted(workspaceId), StringCodec.INSTANCE);
    }
}
