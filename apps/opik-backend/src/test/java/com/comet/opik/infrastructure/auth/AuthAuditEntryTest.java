package com.comet.opik.infrastructure.auth;

import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Auth Audit Entry")
class AuthAuditEntryTest {

    private final RequestContext context = RequestContext.builder()
            .userName(random())
            .workspaceName(random())
            .workspaceId(random())
            .build();

    @Test
    @DisplayName("a device token is identified by its device, as its user name is an email address")
    void deviceToken() {
        context.setCipxDeviceId(random());

        assertThat(AuthAuditEntry.authenticated(context)).isEqualTo(AuthAuditEntry.builder()
                .result(AuthAuditResult.AUTHENTICATED)
                .type(AuthAuditType.DEVICE_TOKEN)
                .workspaceName(context.getWorkspaceName())
                .workspaceId(context.getWorkspaceId())
                .deviceId(context.getCipxDeviceId())
                .build());
    }

    @Test
    @DisplayName("an MCP OAuth token is identified by its user")
    void mcpOAuth() {
        context.setCometCredentials(CometCredentials.username(context.getUserName()));

        assertThat(AuthAuditEntry.authenticated(context)).isEqualTo(AuthAuditEntry.builder()
                .result(AuthAuditResult.AUTHENTICATED)
                .type(AuthAuditType.MCP_OAUTH)
                .userName(context.getUserName())
                .workspaceName(context.getWorkspaceName())
                .workspaceId(context.getWorkspaceId())
                .build());
    }

    private static String random() {
        return RandomStringUtils.secure().nextAlphanumeric(32);
    }
}
