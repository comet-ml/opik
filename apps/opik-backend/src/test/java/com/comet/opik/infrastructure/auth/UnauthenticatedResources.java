package com.comet.opik.infrastructure.auth;

import com.comet.opik.api.resources.oauth.OAuthAuthorizeResource;
import com.comet.opik.api.resources.oauth.OAuthMetadataResource;
import com.comet.opik.api.resources.oauth.OAuthRegisterResource;
import com.comet.opik.api.resources.oauth.OAuthTokenResource;
import com.comet.opik.api.resources.oauth.OAuthValidateTokenResource;
import com.comet.opik.api.resources.v1.internal.AgentInsightsEnrollmentResource;
import com.comet.opik.api.resources.v1.internal.TopicsResource;
import com.comet.opik.api.resources.v1.internal.UsageResource;
import com.comet.opik.api.resources.v1.session.RedirectResource;
import com.comet.opik.infrastructure.health.IsAliveResource;

import java.util.Set;

/**
 * The resources the auth filter doesn't authenticate. {@link AuthFilterCoverageTest} checks both lists against the
 * real filter, and {@link RequiredPermissionsCoverageArchTest} treats every other resource as authenticated. Kept
 * apart from the coverage test so reading them doesn't build its resource mocks.
 */
final class UnauthenticatedResources {

    static final Set<Class<?>> SESSION = Set.of(RedirectResource.class);

    static final Set<Class<?>> PUBLIC = Set.of(
            UsageResource.class,
            AgentInsightsEnrollmentResource.class,
            TopicsResource.class,
            OAuthAuthorizeResource.class,
            OAuthRegisterResource.class,
            OAuthTokenResource.class,
            OAuthMetadataResource.class,
            OAuthValidateTokenResource.class,
            IsAliveResource.class);

    private UnauthenticatedResources() {
    }
}
