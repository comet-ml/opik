package com.comet.opik.infrastructure.auth;

import com.comet.opik.domain.mcpoauth.McpOAuthService;
import com.comet.opik.infrastructure.OpikConfiguration;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.UriInfo;
import lombok.NonNull;

import java.io.IOException;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

public class AuthFilter implements ContainerRequestFilter {

    // Compiled once and reused across requests rather than recompiled on every path check.
    private static final Pattern PRIVATE_PATH_PATTERN = Pattern.compile("/v1/private/.*");
    private static final Pattern AUTHENTICATED_INTERNAL_PATH_PATTERN = Pattern
            .compile(
                    "/v1/internal/(analytics-queries|dashboard-saved-queries|evaluation-starters|cost-intelligence/skills)(/.*)?");
    private static final Pattern SESSION_PATH_PATTERN = Pattern.compile("/v1/session/.*");

    private final AuthService authService;
    private final RequestAuthenticator authenticator;
    private final Provider<RequestContext> requestContext;
    private final boolean auditsRequests;

    @Inject
    public AuthFilter(@NonNull AuthService authService, @NonNull McpOAuthService mcpOAuthService,
            @NonNull CipxTokenValidationService cipxTokenValidationService, @NonNull OpikConfiguration opikConfig,
            @NonNull Provider<RequestContext> requestContext) {
        this.authService = authService;
        this.authenticator = new RequestAuthenticator(authService, mcpOAuthService, cipxTokenValidationService,
                opikConfig);
        this.requestContext = requestContext;
        this.auditsRequests = opikConfig.getAuthentication().auditsRequests();
    }

    @Override
    public void filter(ContainerRequestContext context) throws IOException {

        var headers = getHttpHeaders(context);

        var sessionToken = headers.getCookies().get(RequestContext.SESSION_COOKIE);

        UriInfo uriInfo = context.getUriInfo();
        Optional<String> templatePath = MatchedTemplatePathResolver.resolve(uriInfo);

        // Unlike other /v1/internal/* endpoints, the Agent Insights query executor, the dashboard saved queries
        // Ollie charts run and the evaluation starter build report must be authenticated: they derive the bounding
        // workspace_id from auth (see OPIK-6814 / Agent Insights technical design), so they go through the same
        // authentication path as /v1/private/*.
        if (templatePath.map(AuthFilter::requiresAuthentication).orElse(true)) {
            // Replaced once authentication succeeds; an attempt that throws leaves no identity behind.
            audit(context, AuthAuditEntry::failed);
            authenticator.authenticate(headers, uriInfo, context.getMethod(), getRequiredPermissions(context));
            audit(context, () -> AuthAuditEntry.authenticated(requestContext.get()));
        } else if (templatePath.filter(path -> SESSION_PATH_PATTERN.matcher(path).matches()).isPresent()) {
            audit(context, AuthAuditEntry::failed);
            authService.authenticateSession(sessionToken);
            audit(context, () -> AuthAuditEntry.unverifiedSession(sessionToken));
        }

        requestContext.get().setHeaders(context.getHeaders());
    }

    /** Builds the entry only when it will be logged. */
    private void audit(ContainerRequestContext context, Supplier<AuthAuditEntry> entry) {
        if (auditsRequests) {
            context.setProperty(AuthAuditEntry.PROPERTY, entry.get());
        }
    }

    private static boolean requiresAuthentication(String templatePath) {
        return PRIVATE_PATH_PATTERN.matcher(templatePath).matches()
                || AUTHENTICATED_INTERNAL_PATH_PATTERN.matcher(templatePath).matches();
    }

    @SuppressWarnings("unchecked")
    private List<String> getRequiredPermissions(ContainerRequestContext context) {
        Object permissionsValue = context.getProperty(AuthDynamicFeature.REQUIRED_PERMISSIONS_PROPERTY);
        return permissionsValue instanceof List ? (List<String>) permissionsValue : List.of();
    }

    HttpHeaders getHttpHeaders(ContainerRequestContext context) {
        return new HttpHeaders() {

            @Override
            public List<String> getRequestHeader(String s) {
                return List.of(context.getHeaderString(s));
            }

            @Override
            public String getHeaderString(String s) {
                return context.getHeaderString(s);
            }

            @Override
            public MultivaluedMap<String, String> getRequestHeaders() {
                return context.getHeaders();
            }

            @Override
            public List<MediaType> getAcceptableMediaTypes() {
                return context.getAcceptableMediaTypes();
            }

            @Override
            public List<Locale> getAcceptableLanguages() {
                return context.getAcceptableLanguages();
            }

            @Override
            public MediaType getMediaType() {
                return context.getMediaType();
            }

            @Override
            public Locale getLanguage() {
                return context.getLanguage();
            }

            @Override
            public Map<String, Cookie> getCookies() {
                return context.getCookies();
            }

            @Override
            public Date getDate() {
                return context.getDate();
            }

            @Override
            public int getLength() {
                return context.getLength();
            }
        };
    }
}
