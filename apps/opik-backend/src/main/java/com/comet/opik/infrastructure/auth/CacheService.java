package com.comet.opik.infrastructure.auth;

import com.comet.opik.infrastructure.usagelimit.Quota;
import lombok.Builder;

import java.util.List;
import java.util.Optional;

public interface CacheService {

    @Builder(toBuilder = true)
    record AuthCredentials(
            String userName,
            String workspaceId,
            String workspaceName,
            List<Quota> quotas,
            List<String> permissions,
            String deviceId) {
    }

    /**
     * @param credential the credential exactly as it was presented for validation; implementations key on a digest
     *                   of it, so callers never derive a key themselves
     */
    void cache(CredentialType credentialType, String credential, String requestWorkspaceName,
            List<String> requiredPermissions, AuthCredentials credentials);

    Optional<AuthCredentials> resolve(CredentialType credentialType, String credential, String workspaceName,
            List<String> requiredPermissions);

    /**
     * Whether the last credential validated for the workspace came with quotas, which only workspaces on a free plan
     * have. False when that isn't known.
     */
    boolean isFreePlan(String workspaceId);
}

class NoopCacheService implements CacheService {

    @Override
    public void cache(CredentialType credentialType, String credential, String requestWorkspaceName,
            List<String> requiredPermissions, AuthCredentials credentials) {
        // no-op
    }

    @Override
    public Optional<CacheService.AuthCredentials> resolve(CredentialType credentialType, String credential,
            String workspaceName, List<String> requiredPermissions) {
        return Optional.empty();
    }

    @Override
    public boolean isFreePlan(String workspaceId) {
        return false;
    }
}
