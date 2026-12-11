package com.comet.opik.infrastructure.auth;

import com.comet.opik.infrastructure.CipxTokenValidationConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.glassfish.jersey.client.ClientProperties;

import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Authenticates a CIPX device token: cost-api owns the signing key and the device registry.
 * <p>
 * The validation response carries everything the request context needs, so the caller is resolved from it
 * directly and Platform is not consulted. That is deliberate, not a shortcut: a device token names a
 * machine, not a Comet user, so there is no user for the Platform to authenticate.
 * <p>
 * Caches the resolved caller under the token, mirroring the API-key path, so a warm request is one cache read
 * with no outbound call at all.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Slf4j
public class CipxTokenValidationService {

    private static final String VALIDATE_PATH = "/v1/internal/cipx-device-tokens/validate";
    private static final String INVALID_TOKEN = "CIPX device token is not valid";
    private static final String VALIDATION_UNAVAILABLE = "CIPX device token validation is unavailable";
    private static final String NOT_AN_INGEST_ENDPOINT = "CIPX device tokens are accepted on trace and span ingest only";
    private static final int VALIDATION_READ_TIMEOUT_MILLIS = 5_000;

    private static final String UUID_REGEX = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    /**
     * The only endpoints a device token may reach. Rejection is by this list, never by the absence of a binding.
     * Shape follows {@code RemoteAuthService.PUBLIC_ENDPOINTS}: path regex to allowed methods.
     */
    private static final List<IngestEndpoint> INGEST_ENDPOINTS = List.of(
            new IngestEndpoint(Pattern.compile("^/v1/private/spans/batch/?$"), Set.of("POST", "PATCH")),
            new IngestEndpoint(Pattern.compile("^/v1/private/traces/?$"), Set.of("POST")),
            new IngestEndpoint(Pattern.compile("^/v1/private/traces/" + UUID_REGEX + "/?$"), Set.of("PATCH")));

    private record IngestEndpoint(Pattern path, Set<String> methods) {
    }

    private record ValidateRequest(String token) {
    }

    private final @NonNull Client client;
    private final @NonNull OpikConfiguration opikConfig;
    private final @NonNull CacheService cacheService;
    private final @NonNull Provider<RequestContext> requestContext;

    public void authenticate(@NonNull String token, @NonNull ContextInfoHolder contextInfo) {
        if (!isIngestEndpoint(contextInfo)) {
            log.info("Rejecting CIPX device token outside ingest, method: '{}', path: '{}'", contextInfo.method(),
                    contextInfo.uriInfo().getRequestUri().getPath());
            throw new ClientErrorException(NOT_AN_INGEST_ENDPOINT, Response.Status.FORBIDDEN);
        }

        // The entry has no workspace to key on: a device token belongs to exactly one workspace, which this path
        // learns from the validation response the entry holds, never from the request.
        var cached = cacheService.resolve(CredentialType.CIPX_DEVICE_TOKEN, token, StringUtils.EMPTY,
                List.of());
        if (cached.isPresent()) {
            setCredentialIntoContext(cached.get());
            return;
        }

        var validated = validate(token);
        var credentials = CacheService.AuthCredentials.builder()
                .userName(validated.userName())
                .workspaceId(validated.workspaceId())
                .workspaceName(validated.workspaceName())
                .quotas(List.of())
                .permissions(List.of())
                .deviceId(validated.deviceId())
                .build();
        setCredentialIntoContext(credentials);
        cacheService.cache(CredentialType.CIPX_DEVICE_TOKEN, token, StringUtils.EMPTY, List.of(),
                credentials);
    }

    /**
     * Fills the request context straight from the validation response.
     * <p>
     * <b>Quotas and permissions are deliberately empty.</b> A device token identifies a machine enrolled to an
     * enterprise AI-Spend workspace, not a Comet user, so there is nobody for the Platform to resolve a
     * role or a quota for. Two consequences, both accepted rather than overlooked: {@code @UsageLimited} cannot
     * trip for this credential, and {@code @RequiredPermissions} goes unverified. What bounds the credential
     * instead is {@link #INGEST_ENDPOINTS} -- it may reach the four ingest endpoints and nothing else.
     */
    private void setCredentialIntoContext(CacheService.AuthCredentials credentials) {
        var context = requestContext.get();
        // An email address on this path, where every other credential puts a Comet username.
        context.setUserName(credentials.userName());
        context.setWorkspaceId(credentials.workspaceId());
        context.setWorkspaceName(credentials.workspaceName());
        context.setQuotas(credentials.quotas());
        context.setPermissions(credentials.permissions() == null ? Set.of() : Set.copyOf(credentials.permissions()));
        context.setCipxDeviceId(credentials.deviceId());
    }

    private boolean isIngestEndpoint(ContextInfoHolder contextInfo) {
        String path = contextInfo.uriInfo().getRequestUri().getPath();
        return INGEST_ENDPOINTS.stream()
                .anyMatch(endpoint -> endpoint.path().matcher(path).matches()
                        && endpoint.methods().contains(contextInfo.method()));
    }

    private ValidatedCipxToken validate(String token) {
        var config = config();
        URI target = URI.create(StringUtils.stripEnd(config.getUrl(), "/") + VALIDATE_PATH);

        try (Response response = client.target(target)
                .request()
                .property(ClientProperties.READ_TIMEOUT, VALIDATION_READ_TIMEOUT_MILLIS)
                .accept(MediaType.APPLICATION_JSON)
                .post(Entity.json(new ValidateRequest(token)))) {

            if (response.getStatus() == Response.Status.UNAUTHORIZED.getStatusCode()) {
                throw new ClientErrorException(INVALID_TOKEN, Response.Status.UNAUTHORIZED);
            }
            if (response.getStatus() == Response.Status.FORBIDDEN.getStatusCode()) {
                throw new ClientErrorException(INVALID_TOKEN, Response.Status.FORBIDDEN);
            }
            if (response.getStatusInfo().getFamily() != Response.Status.Family.SUCCESSFUL) {
                log.warn("CIPX token validation replied with status: '{}'", response.getStatus());
                throw new InternalServerErrorException(VALIDATION_UNAVAILABLE);
            }

            var validated = response.readEntity(ValidatedCipxToken.class);
            if (validated == null || StringUtils.isAnyBlank(
                    validated.userName(), validated.workspaceId(), validated.deviceId())) {
                log.warn("CIPX token validation returned an incomplete response");
                throw new ClientErrorException(INVALID_TOKEN, Response.Status.UNAUTHORIZED);
            }
            return validated;
        } catch (ProcessingException unreachable) {
            log.warn("Could not reach the CIPX token validator", unreachable);
            throw new InternalServerErrorException(VALIDATION_UNAVAILABLE);
        }
    }

    private CipxTokenValidationConfig config() {
        return opikConfig.getCipxTokenValidation();
    }
}
