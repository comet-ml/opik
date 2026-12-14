package com.comet.opik.infrastructure.auth;

import lombok.NonNull;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.collections4.CollectionUtils;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The Redis keys of one credential's auth cache entries for one workspace.
 * <ol>
 * <li>Workspace entry. Key pattern: authV4:ws:{credentialType}:{digest}:{workspaceName}.</li>
 * <li>Permission entry, one per permission. Key pattern:
 * authV4:perm:{credentialType}:{digest}:{permission}:{workspaceName}.</li>
 * </ol>
 * The digest is the SHA-256 of the credential, computed here and nowhere else. Every segment before the workspace
 * name has a fixed alphabet that excludes the separator, and the workspace name, the only free text, comes last:
 * two different inputs can never produce the same key.
 */
record AuthCacheKeys(@NonNull String workspaceKey, @NonNull Set<String> permissionKeys) {

    private static final String WORKSPACE_KEY_FORMAT = "authV4:ws:%s:%s:%s";
    private static final String PERMISSION_KEY_FORMAT = "authV4:perm:%s:%s:%s:%s";

    // Keeps the separator out of the permission segment, which the key layout relies on.
    private static final Pattern PERMISSION_NAME = Pattern.compile("[a-z0-9_]+");

    static AuthCacheKeys of(@NonNull CredentialType credentialType, @NonNull String credential,
            @NonNull String workspaceName, Collection<String> permissions) {
        String digest = DigestUtils.sha256Hex(credential);
        Set<String> permissionKeys = new LinkedHashSet<>();
        for (String permission : CollectionUtils.emptyIfNull(permissions)) {
            if (!PERMISSION_NAME.matcher(permission).matches()) {
                throw new IllegalArgumentException("Unsupported permission name: '%s'".formatted(permission));
            }
            permissionKeys.add(
                    PERMISSION_KEY_FORMAT.formatted(credentialType.getValue(), digest, permission, workspaceName));
        }
        return new AuthCacheKeys(
                WORKSPACE_KEY_FORMAT.formatted(credentialType.getValue(), digest, workspaceName), permissionKeys);
    }

    Set<String> all() {
        Set<String> keys = new LinkedHashSet<>(permissionKeys);
        keys.add(workspaceKey);
        return keys;
    }
}
