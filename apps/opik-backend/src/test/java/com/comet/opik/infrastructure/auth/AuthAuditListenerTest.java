package com.comet.opik.infrastructure.auth;

import com.comet.opik.infrastructure.OpikConfiguration;
import org.glassfish.jersey.server.monitoring.RequestEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@DisplayName("Auth Audit Listener")
class AuthAuditListenerTest {

    @ParameterizedTest
    @CsvSource({"true,false", "false,true", "false,false"})
    @DisplayName("listens to no request unless both authentication and the audit log are enabled")
    void disabled(boolean authenticationEnabled, boolean auditLogEnabled) {
        var config = new OpikConfiguration();
        config.getAuthentication().setEnabled(authenticationEnabled);
        config.getAuthentication().setAuditLogEnabled(auditLogEnabled);
        var listener = new AuthAuditListener(config, () -> {
            throw new AssertionError("The request must not be read");
        });

        assertThat(listener.onRequest(mock(RequestEvent.class))).isNull();
    }
}
