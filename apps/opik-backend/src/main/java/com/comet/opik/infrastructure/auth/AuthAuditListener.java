package com.comet.opik.infrastructure.auth;

import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.http.ClientIpResolver;
import com.comet.opik.utils.Logfmt;
import com.google.common.net.HttpHeaders;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.glassfish.jersey.server.monitoring.ApplicationEvent;
import org.glassfish.jersey.server.monitoring.ApplicationEventListener;
import org.glassfish.jersey.server.monitoring.RequestEvent;
import org.glassfish.jersey.server.monitoring.RequestEventListener;

import java.util.LinkedHashMap;

/**
 * Writes one audit line per request that went through authentication, tying the caller to the client's address. A
 * listener rather than a response filter, since response filters don't run for a request that ends in an unmapped
 * exception.
 * <p>
 * The user and the address are logged as they are, since finding the caller behind an address is what the line is for.
 * It has its own logger, not named after the class, so that a deployment can send it to a destination with its own
 * access and retention, and so that {@code OPIK_LOG_LEVEL} doesn't silence it.
 */
@jakarta.ws.rs.ext.Provider
@Singleton
@Slf4j(topic = "opik.audit.auth")
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class AuthAuditListener implements ApplicationEventListener {

    // The caller controls the user agent, so it's capped to keep the line small.
    private static final int MAX_USER_AGENT_LENGTH = 256;

    private final @NonNull OpikConfiguration config;
    private final @NonNull Provider<HttpServletRequest> httpRequest;

    @Override
    public void onEvent(ApplicationEvent event) {
        // Only requests are audited
    }

    @Override
    public RequestEventListener onRequest(RequestEvent requestEvent) {
        var authentication = config.getAuthentication();
        if (!authentication.isEnabled() || !authentication.isAuditLogEnabled()) {
            return null;
        }
        // Read now: a request may finish on another thread, outside the servlet request's scope.
        String remoteAddress = httpRequest.get().getRemoteAddr();
        return event -> {
            if (event.getType() == RequestEvent.Type.FINISHED) {
                logRequest(event, remoteAddress);
            }
        };
    }

    private void logRequest(RequestEvent event, String remoteAddress) {
        var request = event.getContainerRequest();
        if (!(request.getProperty(AuthAuditEntry.PROPERTY) instanceof AuthAuditEntry entry)) {
            return;
        }
        var response = event.getContainerResponse();

        var fields = new LinkedHashMap<String, Object>();
        fields.put("result", entry.result().getValue());
        fields.put("authType", entry.type() == null ? null : entry.type().getValue());
        fields.put("user", entry.userName());
        fields.put("workspace", entry.workspaceName());
        fields.put("workspaceId", entry.workspaceId());
        fields.put("apiKeyId", entry.apiKeyId());
        fields.put("sessionHash", entry.sessionHash());
        fields.put("deviceId", entry.deviceId());
        fields.put("clientIp",
                ClientIpResolver.resolve(request.getHeaderString(HttpHeaders.X_FORWARDED_FOR), remoteAddress));
        fields.put("method", request.getMethod());
        fields.put("route", MatchedTemplatePathResolver.resolve(event.getUriInfo()).orElse(null));
        // No response means an exception no mapper handled, which the container answers with a 500.
        fields.put("status", response == null
                ? Response.Status.INTERNAL_SERVER_ERROR.getStatusCode()
                : response.getStatus());
        fields.put("userAgent",
                StringUtils.truncate(request.getHeaderString(HttpHeaders.USER_AGENT), MAX_USER_AGENT_LENGTH));

        log.info("Auth audit {}", Logfmt.format(fields));
    }
}
