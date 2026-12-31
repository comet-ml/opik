package com.comet.opik.infrastructure.auth;

import jakarta.ws.rs.core.Cookie;
import lombok.Builder;
import lombok.NonNull;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.StringUtils;

/**
 * Who a request was authenticated as, for its audit line. {@link AuthFilter} sets it as a request property, since the
 * line is written after the response, when the request scope may be gone. It never holds a credential.
 */
@Builder(toBuilder = true)
record AuthAuditEntry(
        @NonNull AuthAuditResult result,
        AuthAuditType type,
        String userName,
        String workspaceName,
        String workspaceId,
        String apiKeyId,
        String sessionHash,
        String deviceId) {

    static final String PROPERTY = "auth.auditEntry";

    static AuthAuditEntry failed() {
        return builder().result(AuthAuditResult.FAILED).build();
    }

    static AuthAuditEntry unverifiedSession(Cookie sessionToken) {
        return builder()
                .result(AuthAuditResult.UNVERIFIED)
                .type(AuthAuditType.SESSION)
                .sessionHash(sessionToken == null ? null : hash(sessionToken.getValue()))
                .build();
    }

    static AuthAuditEntry authenticated(@NonNull RequestContext context) {
        var entry = builder()
                .result(AuthAuditResult.AUTHENTICATED)
                .workspaceName(context.getWorkspaceName())
                .workspaceId(context.getWorkspaceId());

        if (StringUtils.isNotBlank(context.getCipxDeviceId())) {
            // The user name of a device token is an email address, which must not be logged.
            return entry.type(AuthAuditType.DEVICE_TOKEN).deviceId(context.getCipxDeviceId()).build();
        }

        entry.userName(context.getUserName());
        var credentials = context.getCometCredentials();
        if (credentials == null) {
            return entry.build();
        }
        return switch (credentials.getKind()) {
            case API_KEY -> entry.type(AuthAuditType.API_KEY).apiKeyId(context.getApiKeyId()).build();
            case SESSION -> entry.type(AuthAuditType.SESSION).sessionHash(hash(credentials.getValue())).build();
            case USERNAME -> entry.type(AuthAuditType.MCP_OAUTH).build();
        };
    }

    private static String hash(String sessionToken) {
        return sessionToken == null ? null : DigestUtils.sha256Hex(sessionToken);
    }
}
