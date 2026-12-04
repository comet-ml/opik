package com.comet.opik.infrastructure.auth;

import com.comet.opik.infrastructure.usagelimit.Quota;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Builder;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.List;
import java.util.Optional;

interface CacheService {

    /**
     * The kind of credential an entry was cached for. It is part of the cache key, so two kinds never share an
     * entry even when their values are equal.
     */
    @Getter
    @RequiredArgsConstructor
    enum CredentialType {
        API_KEY("apikey"),
        CIPX_DEVICE_TOKEN("cipx");

        private final String value;
    }

    // Unknown properties are ignored so that an instance still reads entries written by a newer one during a
    // rolling upgrade.
    @JsonIgnoreProperties(ignoreUnknown = true)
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
}
