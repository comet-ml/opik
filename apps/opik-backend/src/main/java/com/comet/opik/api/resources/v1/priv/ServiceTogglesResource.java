package com.comet.opik.api.resources.v1.priv;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.domain.topics.TopicWorkspaceService;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.TopicsStage;
import com.comet.opik.infrastructure.auth.OrganizationResolver;
import com.comet.opik.infrastructure.auth.RequestContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Path("/v1/private/toggles/")
@Produces(MediaType.APPLICATION_JSON)
@Timed
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Tag(name = "Service Toggles", description = "Service Toggles resources")
public class ServiceTogglesResource {

    private final @NonNull OpikConfiguration config;
    private final @NonNull TopicWorkspaceService topicWorkspaces;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull OrganizationResolver organizationResolver;

    @GET
    @Operation(operationId = "getServiceToggles", summary = "Get Service Toggles", description = "Get Service Toggles", responses = {
            @ApiResponse(responseCode = "200", description = "Service Toggles", content = @Content(schema = @Schema(implementation = ServiceTogglesConfig.class)))})
    public Response getToggles() {
        ServiceTogglesConfig toggles = config.getServiceToggles();
        boolean pythonEvaluatorAllowed = toggles.isPythonEvaluatorAllowed(requestContext.get().getUserName());
        return Response.ok()
                .entity(toggles.withCustomChartsEnabledForWorkspace(config.getCustomCharts().isEnabled(toggles))
                        .withTopicsEnabled(isTopicsEnabled())
                        .withPythonEvaluatorEnabled(pythonEvaluatorAllowed)
                        .withTraceThreadPythonEvaluatorEnabled(pythonEvaluatorAllowed)
                        .withSpanUserDefinedMetricPythonEnabled(pythonEvaluatorAllowed)
                        .withCostCenterEnabled(!organizationResolver.organizationsManagedByComet()))
                .build();
    }

    /**
     * The same rule as the topics read API: topics on, and the caller's workspace eligible at the {@code ui} stage.
     * Otherwise the API answers 501 or status disabled. The eligibility check reads MySQL only for a workspace the Helm
     * list has at that stage. A failed read turns topics off for this response, so the other toggles still load.
     */
    private boolean isTopicsEnabled() {
        if (!config.getTopics().isEnabled()) {
            return false;
        }
        var workspaceId = requestContext.get().getWorkspaceId();
        try {
            return topicWorkspaces.reaches(workspaceId, TopicsStage.UI);
        } catch (RuntimeException exception) {
            // No stack trace: during an outage every toggles request lands here.
            log.warn("Failed to read topics eligibility for workspace '{}', topics_enabled is false: {}", workspaceId,
                    exception.toString());
            return false;
        }
    }
}
