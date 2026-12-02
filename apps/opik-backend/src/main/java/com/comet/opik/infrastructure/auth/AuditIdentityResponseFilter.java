package com.comet.opik.infrastructure.auth;

import com.comet.opik.api.Visibility;
import com.google.common.base.Throwables;
import com.google.inject.OutOfScopeException;
import com.google.inject.ProvisionException;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.HttpHeaders;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;

/**
 * Reports who made a request, so the frontend nginx can put it in its access log (DND-2247).
 *
 * <p>nginx only sees an {@code Authorization} header or a session cookie; it is this service that resolves them to
 * a user. This filter echoes that identity back in two internal response headers, which nginx reads as
 * {@code $upstream_http_opik_audit_user} / {@code $upstream_http_opik_audit_cred} and hides from the client with
 * {@code proxy_hide_header}:
 * <ul>
 * <li>{@value #AUDIT_USER_HEADER}: the authenticated user name.</li>
 * <li>{@value #AUDIT_CRED_HEADER}: the first {@value #CRED_ID_LENGTH} hex characters of the SHA-256 of the
 * credential (API key or session token). It tells two credentials of one user apart without revealing either.
 * The credential itself is never written to a header.</li>
 * </ul>
 * A request that did not authenticate carries neither header.
 */
@jakarta.ws.rs.ext.Provider
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class AuditIdentityResponseFilter implements ContainerResponseFilter {

    public static final String AUDIT_USER_HEADER = "Opik-Audit-User";
    public static final String AUDIT_CRED_HEADER = "Opik-Audit-Cred";

    static final int CRED_ID_LENGTH = 12;

    private final @NonNull Provider<RequestContext> requestContext;

    @Override
    public void filter(ContainerRequestContext request, ContainerResponseContext response) throws IOException {
        RequestContext context;
        try {
            context = requestContext.get();
        } catch (OutOfScopeException e) {
            return;
        } catch (ProvisionException e) {
            // Guice reports a missing request scope as a ProvisionException wrapping an OutOfScopeException; any
            // other cause is a real provider fault and must not be hidden.
            if (Throwables.getCausalChain(e).stream().noneMatch(OutOfScopeException.class::isInstance)) {
                throw e;
            }
            return;
        }

        // A public endpoint answered after the credential was rejected: the caller is anonymous, not "Public",
        // and the credential on the request is the rejected one, so neither is reported.
        if (context.getVisibility() == Visibility.PUBLIC) {
            return;
        }

        String userName = sanitize(context.getUserName());
        if (StringUtils.isBlank(userName)) {
            return;
        }

        response.getHeaders().putSingle(AUDIT_USER_HEADER, userName);

        // The API key or session token; for OAuth callers there is no stored key, so fall back to the bearer token.
        String credential = StringUtils.firstNonBlank(context.getApiKey(),
                request.getHeaderString(HttpHeaders.AUTHORIZATION));
        if (StringUtils.isNotBlank(credential)) {
            response.getHeaders().putSingle(AUDIT_CRED_HEADER, credentialId(credential));
        }
    }

    static String credentialId(@NonNull String credential) {
        return DigestUtils.sha256Hex(credential).substring(0, CRED_ID_LENGTH);
    }

    // The user name comes from another service and ends up in a response header: drop control characters.
    private static String sanitize(String value) {
        return value == null ? null : value.replaceAll("\\p{Cntrl}", "").strip();
    }
}
