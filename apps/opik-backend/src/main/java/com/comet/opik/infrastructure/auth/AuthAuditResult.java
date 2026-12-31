package com.comet.opik.infrastructure.auth;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
enum AuthAuditResult {
    AUTHENTICATED("authenticated"),
    FAILED("failed"),
    /** A session route: the filter only checks that the cookie is there, and the endpoint verifies it afterwards. */
    UNVERIFIED("unverified");

    private final String value;
}
