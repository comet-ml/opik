package com.comet.opik.infrastructure.auth;

import com.comet.opik.utils.JsonUtils;
import com.google.common.base.Throwables;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBatchReactive;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.codec.StringCodec;

import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Caches the outcome of authenticating a credential, so that a warm request needs no call to the auth service.
 * <p>
 * Two kinds of entries, under the keys built by {@link AuthCacheKeys}, both strings written with their TTL in a
 * single command:
 * <ol>
 * <li>Workspace entry: the resolved caller as JSON.</li>
 * <li>Permission entry: present when the permission was granted. Only used when requiredPermissions are
 * specified.</li>
 * </ol>
 * It also marks the workspaces on a free plan, for the work done later without a credential.
 */
@Slf4j
@RequiredArgsConstructor
class AuthCredentialsCacheService implements CacheService {

    private static final String GRANTED = "1";
    private static final String FREE_PLAN_KEY = "workspace_free_plan:%s";
    private static final Duration FREE_PLAN_TTL = Duration.ofHours(1);

    private final @NonNull RedissonReactiveClient redissonClient;
    private final int ttlInSeconds;

    @Override
    public Optional<AuthCredentials> resolve(@NonNull CredentialType credentialType, @NonNull String credential,
            @NonNull String workspaceName, List<String> requiredPermissions) {
        var keys = AuthCacheKeys.of(credentialType, credential, workspaceName, requiredPermissions);
        Set<String> allKeys = keys.all();

        Map<String, String> entries = withoutCommandDetails(
                () -> redissonClient.getBuckets(StringCodec.INSTANCE)
                        .<String>get(allKeys.toArray(String[]::new))
                        .block());
        if (entries == null || !entries.keySet().containsAll(allKeys)) {
            return Optional.empty();
        }
        try {
            // Unknown properties are ignored, so that an instance still reads the entries a newer one writes
            // during a rolling upgrade.
            return Optional.ofNullable(JsonUtils.readValueIgnoringUnknownProperties(
                    entries.get(keys.workspaceKey()), AuthCredentials.class));
        } catch (UncheckedIOException unreadable) {
            // A miss sends the request through full authentication, which then overwrites the entry. The
            // exception's message quotes the entry, so only its type is logged.
            log.warn("Ignoring an unreadable auth cache entry, exception '{}'",
                    unreadable.getCause().getClass().getSimpleName());
            return Optional.empty();
        }
    }

    @Override
    public void cache(
            @NonNull CredentialType credentialType,
            @NonNull String credential,
            @NonNull String requestWorkspaceName,
            List<String> requiredPermissions,
            @NonNull AuthCredentials credentials) {
        Duration ttl = Duration.ofSeconds(ttlInSeconds);
        var keys = AuthCacheKeys.of(credentialType, credential, requestWorkspaceName, requiredPermissions);
        var entry = credentials.toBuilder()
                .workspaceName(Optional.ofNullable(credentials.workspaceName()).orElse(requestWorkspaceName))
                .quotas(Optional.ofNullable(credentials.quotas()).orElse(List.of()))
                .permissions(Optional.ofNullable(credentials.permissions()).orElse(List.of()))
                .build();

        RBatchReactive batch = redissonClient.createBatch();
        batch.getBucket(keys.workspaceKey(), StringCodec.INSTANCE).set(JsonUtils.writeValueAsString(entry), ttl);
        for (String permissionKey : keys.permissionKeys()) {
            batch.getBucket(permissionKey, StringCodec.INSTANCE).set(GRANTED, ttl);
        }
        var freePlan = batch.getBucket(FREE_PLAN_KEY.formatted(credentials.workspaceId()), StringCodec.INSTANCE);
        if (entry.quotas().isEmpty()) {
            freePlan.delete();
        } else {
            freePlan.set(GRANTED, FREE_PLAN_TTL);
        }
        withoutCommandDetails(() -> batch.execute().block());
    }

    @Override
    public boolean isFreePlan(@NonNull String workspaceId) {
        return Boolean.TRUE.equals(withoutCommandDetails(() -> redissonClient
                .getBucket(FREE_PLAN_KEY.formatted(workspaceId), StringCodec.INSTANCE)
                .isExists()
                .block()));
    }

    /**
     * Redisson puts a command's keys and values in its exception messages, so a failure is rethrown naming only
     * its type, with no message, cause, stack or suppressed exceptions of the original. The stack is the caller's:
     * the original's is mostly Netty event-loop frames.
     */
    private static <T> T withoutCommandDetails(Supplier<T> redisCall) {
        try {
            return redisCall.get();
        } catch (RuntimeException exception) {
            Throwable root = Throwables.getRootCause(exception);
            var stripped = new IllegalStateException(
                    "Auth cache call failed, exception '%s'".formatted(root.getClass().getName()));
            throw stripped;
        }
    }
}
