package com.comet.opik.infrastructure.auth;

import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import static com.comet.opik.infrastructure.auth.CredentialType.API_KEY;
import static com.comet.opik.infrastructure.auth.CredentialType.CIPX_DEVICE_TOKEN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthCacheKeysTest {

    @Test
    void of__whenPermissionsAreGiven__thenKeysFollowTheLayout() {
        String credential = getRandomId();
        String workspaceName = getRandomId();

        var keys = AuthCacheKeys.of(API_KEY, credential, workspaceName,
                List.of("dashboard_view", "trace_delete", "dashboard_view"));

        assertThat(keys.workspaceKey())
                .isEqualTo("authV4:ws:apikey:%s:%s".formatted(sha256Hex(credential), workspaceName));
        assertThat(keys.permissionKeys()).containsExactly(
                "authV4:perm:apikey:%s:dashboard_view:%s".formatted(sha256Hex(credential), workspaceName),
                "authV4:perm:apikey:%s:trace_delete:%s".formatted(sha256Hex(credential), workspaceName));
        assertThat(keys.all()).hasSize(3).contains(keys.workspaceKey()).containsAll(keys.permissionKeys());
    }

    @Test
    void of__whenNoPermissionsAreGiven__thenOnlyTheWorkspaceKeyExists() {
        String credential = getRandomId();
        String workspaceName = getRandomId();

        var keys = AuthCacheKeys.of(CIPX_DEVICE_TOKEN, credential, workspaceName, null);

        assertThat(keys.all())
                .containsExactly("authV4:ws:cipx:%s:%s".formatted(sha256Hex(credential), workspaceName));
    }

    @ParameterizedTest
    @EnumSource(WorkspaceUserPermission.class)
    void of__whenAnyWorkspaceUserPermissionIsGiven__thenItIsSupported(WorkspaceUserPermission permission) {
        var keys = AuthCacheKeys.of(API_KEY, getRandomId(), getRandomId(), List.of(permission.getValue()));

        assertThat(keys.permissionKeys()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"dashboard:view", "Dashboard_View", "dashboard-view", ""})
    void of__whenPermissionNameIsNotSupported__thenRejected(String permission) {
        assertThatThrownBy(() -> AuthCacheKeys.of(API_KEY, getRandomId(), getRandomId(), List.of(permission)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static String getRandomId() {
        return RandomStringUtils.secure().nextAlphanumeric(32);
    }

    // Computed with the JDK alone, so the expectation does not share an implementation with the code under test.
    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
