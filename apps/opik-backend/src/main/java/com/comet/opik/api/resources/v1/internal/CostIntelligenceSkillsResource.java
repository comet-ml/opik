package com.comet.opik.api.resources.v1.internal;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.domain.CostIntelligenceSkillsClient;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.RequiredPermissions;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.ratelimit.RateLimited;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.nio.charset.StandardCharsets;
import java.util.function.Function;

/**
 * Internal routes the skill reviews agent uses to reach the skill library and review store in cost-api. A fixed list,
 * never a general proxy: each route maps to one cost-api route, and cost-api's status and body come back unchanged.
 * 501 when skill reviews are off, 403 outside a Cost Intelligence workspace.
 */
@Path("/v1/internal/cost-intelligence/skills")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Timed
@Slf4j
@Tag(name = "Cost Intelligence skills", description = "Internal forwarding of skill library and review calls to cost-api")
public class CostIntelligenceSkillsResource {

    /** Mirrors cost-api's skill name pattern (cost_api/skill_library/manifest.py). */
    static final String NAME_PATTERN = "^[A-Za-z0-9_:-][A-Za-z0-9._:-]{0,127}$";

    /** Matches cost-api's review body cap. */
    static final int MAX_BODY_BYTES = 2 * 1024 * 1024;

    private final CostIntelligenceSkillsClient skillsClient;
    private final Provider<RequestContext> requestContext;
    private final ServiceTogglesConfig serviceToggles;

    // Hand-written rather than Lombok's: image builds do not read lombok.config, so a generated constructor loses the
    // @Config qualifier.
    @Inject
    public CostIntelligenceSkillsResource(@NonNull CostIntelligenceSkillsClient skillsClient,
            @NonNull Provider<RequestContext> requestContext,
            @NonNull @Config("serviceToggles") ServiceTogglesConfig serviceToggles) {
        this.skillsClient = skillsClient;
        this.requestContext = requestContext;
        this.serviceToggles = serviceToggles;
    }

    @GET
    @Path("/library")
    @Operation(operationId = "listCostIntelligenceSkills", summary = "List the skill library")
    @RequiredPermissions(WorkspaceUserPermission.PROJECT_DATA_VIEW)
    public Response listSkills(@HeaderParam(HttpHeaders.AUTHORIZATION) String authorization) {
        return forward(workspace -> skillsClient.get("/library", authorization, workspace));
    }

    @GET
    @Path("/library/{name}/versions")
    @Operation(operationId = "listCostIntelligenceSkillVersions", summary = "List the versions of a skill")
    @RequiredPermissions(WorkspaceUserPermission.PROJECT_DATA_VIEW)
    public Response listVersions(@PathParam("name") @NotNull @Pattern(regexp = NAME_PATTERN) String name,
            @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization) {
        return forward(workspace -> skillsClient.get("/library/%s/versions".formatted(name), authorization, workspace));
    }

    @GET
    @Path("/library/{name}/versions/{version}")
    @Operation(operationId = "getCostIntelligenceSkillVersion", summary = "Get one version of a skill, with its files")
    @RequiredPermissions(WorkspaceUserPermission.PROJECT_DATA_VIEW)
    public Response getVersion(@PathParam("name") @NotNull @Pattern(regexp = NAME_PATTERN) String name,
            @PathParam("version") @Min(1) int version,
            @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization) {
        return forward(workspace -> skillsClient.get("/library/%s/versions/%d".formatted(name, version), authorization,
                workspace));
    }

    @GET
    @Path("/reviews/state")
    @Operation(operationId = "getCostIntelligenceSkillReviewsState", summary = "Get what was reviewed and decided per skill")
    @RequiredPermissions(WorkspaceUserPermission.PROJECT_DATA_VIEW)
    public Response getReviewsState(@HeaderParam(HttpHeaders.AUTHORIZATION) String authorization) {
        return forward(workspace -> skillsClient.get("/reviews/state", authorization, workspace));
    }

    @POST
    @Path("/reviews")
    @Operation(operationId = "createCostIntelligenceSkillReview", summary = "Record a skill review outcome")
    @RateLimited
    @RequiredPermissions(WorkspaceUserPermission.PROJECT_DATA_VIEW)
    public Response createReview(@NotNull String body,
            @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization) {
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_BODY_BYTES) {
            throw new ClientErrorException("Review body is too large", Response.Status.REQUEST_ENTITY_TOO_LARGE);
        }
        return forward(workspace -> skillsClient.post("/reviews", body, authorization, workspace));
    }

    private Response forward(Function<String, Response> call) {
        var context = requestContext.get();
        SkillReviewsGuard.check(serviceToggles, context);
        // The resolved workspace name, not the raw header, so cost-api sees what the guard checked.
        try (Response upstream = call.apply(context.getWorkspaceName())) {
            // Body as text, so cost-api's reply (or its error) reaches the caller byte for byte.
            var forwarded = Response.status(upstream.getStatus())
                    .entity(upstream.hasEntity() ? upstream.readEntity(String.class) : null);
            if (upstream.getMediaType() != null) {
                forwarded.type(upstream.getMediaType());
            }
            return forwarded.build();
        } catch (ProcessingException e) {
            log.warn("cost-api skills call failed", e);
            return Response.status(Response.Status.BAD_GATEWAY).build();
        }
    }
}
