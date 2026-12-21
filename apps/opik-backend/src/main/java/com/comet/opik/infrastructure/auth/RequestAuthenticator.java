package com.comet.opik.infrastructure.auth;

import com.comet.opik.domain.mcpoauth.McpOAuthService;
import com.comet.opik.domain.mcpoauth.McpOAuthTokenUtils;
import com.comet.opik.domain.mcpoauth.ValidatedToken;
import com.comet.opik.infrastructure.OpikConfiguration;
import jakarta.inject.Inject;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.util.List;

/**
 * Authenticates a request through the credential it carries: an MCP OAuth token, a device token or an api key or
 * session. {@link AuthFilter} runs it with the endpoint's required permissions; {@link #isGranted} runs it again
 * for a permission that only some requests of an endpoint need, which the endpoint can't declare.
 */
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class RequestAuthenticator {

    private final @NonNull AuthService authService;
    private final @NonNull McpOAuthService mcpOAuthService;
    private final @NonNull CipxTokenValidationService cipxTokenValidationService;
    private final @NonNull OpikConfiguration opikConfig;

    /**
     * Authenticates the request and checks that the caller holds the required permissions, setting the caller into
     * the request context. Throws the authentication's {@link ClientErrorException} otherwise.
     */
    public void authenticate(@NonNull HttpHeaders headers, @NonNull UriInfo uriInfo, @NonNull String method,
            @NonNull List<String> requiredPermissions) {
        var contextInfo = ContextInfoHolder.builder()
                .uriInfo(uriInfo)
                .method(method)
                .requiredPermissions(requiredPermissions)
                .build();
        String authHeader = headers.getHeaderString(HttpHeaders.AUTHORIZATION);
        if (opikConfig.getMcpOAuth().isEnabled() && McpOAuthTokenUtils.isMcpOAuthToken(authHeader)) {
            String token = McpOAuthTokenUtils.extractBearerToken(authHeader);
            ValidatedToken validatedToken = mcpOAuthService.validateAccessTokenForWorkspace(
                    token, headers.getHeaderString(RequestContext.WORKSPACE_HEADER));
            authService.authorizeOAuth(validatedToken, contextInfo);
        } else if (opikConfig.getCipxTokenValidation().isEnabled() && CipxTokenUtils.isCipxToken(authHeader)) {
            cipxTokenValidationService.authenticate(authHeader, contextInfo);
        } else {
            authService.authenticate(headers, headers.getCookies().get(RequestContext.SESSION_COOKIE), contextInfo);
        }
    }

    /**
     * Whether the caller of an authenticated request also holds the permission, answered the way the endpoint
     * checks are: a credential whose authentication doesn't check permissions, such as a local installation's,
     * holds it. Must run on the request thread, since authenticating sets the request context. An authentication
     * failure other than the permission's 403 is thrown.
     */
    public boolean isGranted(@NonNull HttpHeaders headers, @NonNull UriInfo uriInfo, @NonNull String method,
            @NonNull WorkspaceUserPermission permission) {
        try {
            authenticate(headers, uriInfo, method, List.of(permission.getValue()));
            return true;
        } catch (ClientErrorException exception) {
            if (exception.getResponse().getStatus() == Response.Status.FORBIDDEN.getStatusCode()) {
                return false;
            }
            throw exception;
        }
    }
}
