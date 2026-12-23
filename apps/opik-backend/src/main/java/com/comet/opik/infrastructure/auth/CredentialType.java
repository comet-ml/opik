package com.comet.opik.infrastructure.auth;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * The kind of credential an auth cache entry was written for. It is part of the cache key, so two kinds never
 * share an entry even when their values are equal.
 */
@Getter
@RequiredArgsConstructor
enum CredentialType {
    API_KEY("apikey"),
    CIPX_DEVICE_TOKEN("cipx");

    private final String value;
}
