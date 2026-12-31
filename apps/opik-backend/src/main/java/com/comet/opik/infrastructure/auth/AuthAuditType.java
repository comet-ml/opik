package com.comet.opik.infrastructure.auth;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
enum AuthAuditType {
    API_KEY("api_key"),
    SESSION("session"),
    MCP_OAUTH("mcp_oauth"),
    DEVICE_TOKEN("device_token");

    private final String value;
}
