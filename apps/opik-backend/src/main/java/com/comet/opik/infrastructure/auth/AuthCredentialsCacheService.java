package com.comet.opik.infrastructure.auth;

import com.comet.opik.utils.JsonUtils;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.collections4.CollectionUtils;
import org.redisson.api.RBatchReactive;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.codec.StringCodec;

import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Caches the outcome of authenticating a credential, so that a warm request needs no call to the auth service.
 * <p>
 * Two kinds of entries, both strings written with their TTL in a single command:
 * <ol>
 * <li>Workspace entry. Key pattern: authV4:ws:{credentialType}:{digest}:{workspaceName}, value: the resolved
 * caller as JSON.</li>
 * <li>Permission entry. Key pattern: authV4:perm:{credentialType}:{digest}:{permission}:{workspaceName}, present
 * when the permission was granted. Only used when requiredPermissions are specified.</li>
 * </ol>
 * The digest is the SHA-256 of the credential, computed here and nowhere else. Every segment before the workspace
 * name has a fixed alphabet that excludes the separator, and the workspace name, the only free text, comes last:
 * two different inputs can never produce the same key.
 */
@Slf4j
@RequiredArgsConstructor
class AuthCredentialsCacheService implements CacheService {

    private static final String WORKSPACE_KEY_FORMAT = "authV4:ws:%s:%s:%s";
    private static final String PERMISSION_KEY_FORMAT = "authV4:perm:%s:%s:%s:%s";

    // Keeps the separator out of the permission segment, which the key layout relies on.
    private static final Pattern PERMISSION_NAME = Pattern.compile("[a-z0-9_]+");

    private static final String GRANTED = "1";

    private final @NonNull RedissonReactiveClient redissonClient;
    private final int ttlInSeconds;

    @Override
    public Optional<AuthCredentials> resolve(@NonNull CredentialType credentialType, @NonNull String credential,
            @NonNull String workspaceName, List<String> requiredPermissions) {
        String digest = DigestUtils.sha256Hex(credential);
        String workspaceKey = getWorkspaceKey(credentialType, digest, workspaceName);
        Set<String> keys = getPermissionKeys(credentialType, digest, workspaceName, requiredPermissions);
        keys.add(workspaceKey);

        Map<String, String> entries = redissonClient.getBuckets(StringCodec.INSTANCE)
                .<String>get(keys.toArray(String[]::new))
                .block();
        if (entries == null || !entries.keySet().containsAll(keys)) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(JsonUtils.readValue(entries.get(workspaceKey), AuthCredentials.class));
        } catch (UncheckedIOException unreadable) {
            // A miss sends the request through full authentication, which then overwrites the entry.
            log.warn("Ignoring an unreadable auth cache entry");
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
        String digest = DigestUtils.sha256Hex(credential);
        var entry = credentials.toBuilder()
                .workspaceName(Optional.ofNullable(credentials.workspaceName()).orElse(requestWorkspaceName))
                .quotas(Optional.ofNullable(credentials.quotas()).orElse(List.of()))
                .permissions(Optional.ofNullable(credentials.permissions()).orElse(List.of()))
                .build();

        RBatchReactive batch = redissonClient.createBatch();
        batch.getBucket(getWorkspaceKey(credentialType, digest, requestWorkspaceName), StringCodec.INSTANCE)
                .set(JsonUtils.writeValueAsString(entry), ttl);
        for (String permissionKey : getPermissionKeys(credentialType, digest, requestWorkspaceName,
                requiredPermissions)) {
            batch.getBucket(permissionKey, StringCodec.INSTANCE).set(GRANTED, ttl);
        }
        batch.execute().block();
    }

    private String getWorkspaceKey(CredentialType credentialType, String digest, String workspaceName) {
        return WORKSPACE_KEY_FORMAT.formatted(credentialType.getValue(), digest, workspaceName);
    }

    private Set<String> getPermissionKeys(CredentialType credentialType, String digest, String workspaceName,
            List<String> permissions) {
        Set<String> keys = new LinkedHashSet<>();
        for (String permission : CollectionUtils.emptyIfNull(permissions)) {
            if (!PERMISSION_NAME.matcher(permission).matches()) {
                throw new IllegalArgumentException("Unsupported permission name: '%s'".formatted(permission));
            }
            keys.add(PERMISSION_KEY_FORMAT.formatted(credentialType.getValue(), digest, permission, workspaceName));
        }
        return keys;
    }
}
