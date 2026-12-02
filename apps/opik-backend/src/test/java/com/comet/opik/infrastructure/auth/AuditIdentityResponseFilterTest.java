package com.comet.opik.infrastructure.auth;

import com.comet.opik.api.Visibility;
import com.google.inject.OutOfScopeException;
import com.google.inject.ProvisionException;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.comet.opik.infrastructure.auth.AuditIdentityResponseFilter.AUDIT_CRED_HEADER;
import static com.comet.opik.infrastructure.auth.AuditIdentityResponseFilter.AUDIT_USER_HEADER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("AuditIdentityResponseFilter Tests")
class AuditIdentityResponseFilterTest {

    private final ContainerRequestContext request = mock(ContainerRequestContext.class);
    private final ContainerResponseContext response = mock(ContainerResponseContext.class);
    private final MultivaluedMap<String, Object> responseHeaders = new MultivaluedHashMap<>();

    @BeforeEach
    void setUp() {
        when(response.getHeaders()).thenReturn(responseHeaders);
    }

    private void run(RequestContext context) throws Exception {
        new AuditIdentityResponseFilter(() -> context).filter(request, response);
    }

    @Test
    @DisplayName("authenticated request: reports the user and a hash prefix of the API key, never the key")
    void reportsUserAndCredentialId() throws Exception {
        var apiKey = "super-secret-api-key";

        run(RequestContext.builder().userName("jane").apiKey(apiKey).build());

        assertThat(responseHeaders.getFirst(AUDIT_USER_HEADER)).isEqualTo("jane");
        var credId = (String) responseHeaders.getFirst(AUDIT_CRED_HEADER);
        assertThat(credId).isEqualTo(DigestUtils.sha256Hex(apiKey).substring(0, 12));
        assertThat(credId).doesNotContain(apiKey);
    }

    @Test
    @DisplayName("OAuth caller has no stored key: the credential id comes from the bearer token")
    void fallsBackToAuthorizationHeader() throws Exception {
        when(request.getHeaderString(HttpHeaders.AUTHORIZATION)).thenReturn("Bearer oauth-token");

        run(RequestContext.builder().userName("jane").build());

        assertThat(responseHeaders.getFirst(AUDIT_CRED_HEADER))
                .isEqualTo(DigestUtils.sha256Hex("Bearer oauth-token").substring(0, 12));
    }

    @Test
    @DisplayName("unauthenticated request: no headers, even when a credential was sent")
    void unauthenticatedRequestHasNoHeaders() throws Exception {
        run(RequestContext.builder().apiKey("rejected-key").build());

        assertThat(responseHeaders).isEmpty();
    }

    @Test
    @DisplayName("control characters are stripped from the user name")
    void stripsControlCharacters() throws Exception {
        run(RequestContext.builder().userName("jane\r\nX-Evil: 1").apiKey("k").build());

        assertThat(responseHeaders.getFirst(AUDIT_USER_HEADER)).isEqualTo("janeX-Evil: 1");
    }

    @Test
    @DisplayName("public endpoint after a rejected credential: anonymous, so no headers and no hash of the rejected key")
    void publicEndpointHasNoHeaders() throws Exception {
        when(request.getHeaderString(HttpHeaders.AUTHORIZATION)).thenReturn("Bearer rejected");

        run(RequestContext.builder().userName("Public").visibility(Visibility.PUBLIC).build());

        assertThat(responseHeaders).isEmpty();
    }

    @Test
    @DisplayName("outside a request scope the filter does nothing instead of failing the response")
    void outOfScopeDoesNothing() throws Exception {
        new AuditIdentityResponseFilter(() -> {
            throw new OutOfScopeException("out of scope");
        }).filter(request, response);

        new AuditIdentityResponseFilter(() -> {
            throw new ProvisionException(List.of(new com.google.inject.spi.Message("out of scope",
                    new OutOfScopeException("out of scope"))));
        }).filter(request, response);

        assertThat(responseHeaders).isEmpty();
    }

    @Test
    @DisplayName("a provider fault other than a missing request scope is not hidden")
    void otherProvisionFailuresPropagate() {
        var filter = new AuditIdentityResponseFilter(() -> {
            throw new ProvisionException(List.of(new com.google.inject.spi.Message("boom")));
        });

        assertThatThrownBy(() -> filter.filter(request, response)).isInstanceOf(ProvisionException.class);
    }
}
