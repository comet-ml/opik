package com.comet.opik.infrastructure.auth;

import reactor.core.publisher.Mono;

public interface OrganizationResolver {

    /**
     * The organization of the current request or background job.
     * <p>
     * Emits the organization ID, or completes empty when it is unknown: the workspace has no Comet organization, the
     * lookup is off or failed, or the context holds no workspace. It never errors, so callers can fall back to
     * workspace-level behaviour. Without Comet it always emits the default organization.
     */
    Mono<String> organizationId();

    /**
     * Like {@link #organizationId()}, from the same cache, but errors when the organization couldn't be found out:
     * Comet failed with nothing cached, or the cache couldn't be read. For a caller that must not mistake a failed
     * lookup for "no organization" but can't ask Comet on every call, such as span pricing.
     */
    Mono<String> organizationIdOrError();

    /**
     * Checks that the caller of the current request is an admin of its workspace's organization, and emits that
     * organization's ID, so a write can be scoped to the organization it was authorized for.
     * <p>
     * Errors with {@link jakarta.ws.rs.ForbiddenException} (403) when the caller isn't an admin or the organization is
     * unknown, and with {@link jakarta.ws.rs.ServiceUnavailableException} (503) when Comet can't be asked. Without
     * Comet there are no roles, so every caller passes and gets the default organization.
     */
    Mono<String> requireOrganizationAdmin();

    /**
     * Asks Comet for the organization of the current request's workspace, for a read that must not mistake a failed
     * lookup for "no organization".
     * <p>
     * Emits the organization ID, or completes empty when the workspace has none or Comet denies the caller. Errors with
     * {@link jakarta.ws.rs.ServiceUnavailableException} (503) when Comet can't be asked. A request it can't ask Comet
     * for (no Comet credentials, the default workspace) gets {@link #organizationId()}. Without Comet it always emits
     * the default organization.
     */
    Mono<String> fetchOrganizationId();

    boolean organizationsManagedByComet();
}
