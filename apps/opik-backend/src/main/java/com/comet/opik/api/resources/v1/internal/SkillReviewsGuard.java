package com.comet.opik.api.resources.v1.internal;

import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

/**
 * The checks shared by every skill reviews route: the toggle, then a Cost Intelligence workspace. There is no admin
 * check here: in an {@code __ai_spend_} workspace the platform's auth refuses any required permission to a non-admin
 * member, so {@code @RequiredPermissions} passes only for org admins and service accounts allowed in the workspace.
 */
@UtilityClass
class SkillReviewsGuard {

    /** Not the older __cc_ workspaces, which hold no skill flags. The platform reserves both prefixes. */
    static final String WORKSPACE_PREFIX = "__ai_spend_";

    /** Throws 501 when skill reviews are off and 403 outside a Cost Intelligence workspace. */
    static void check(@NonNull ServiceTogglesConfig serviceToggles, @NonNull RequestContext context) {
        if (!serviceToggles.isSkillReviewsActive()) {
            throw new ServerErrorException(Response.Status.NOT_IMPLEMENTED);
        }
        String workspaceName = context.getWorkspaceName();
        if (workspaceName == null || !workspaceName.startsWith(WORKSPACE_PREFIX)) {
            throw new ForbiddenException(
                    "Skill reviews are only available in a Cost Intelligence workspace");
        }
    }
}
