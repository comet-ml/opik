package com.comet.opik.api.resources.utils.resources;

import com.comet.opik.api.EvaluationStarter;
import com.comet.opik.api.EvaluationStarterBuild;
import com.comet.opik.api.EvaluationStarterBuildReport;
import com.comet.opik.api.EvaluationStarterBuildRequest;
import com.comet.opik.api.EvaluationStarterGuide;
import com.comet.opik.api.EvaluationStarterOffer;
import com.comet.opik.api.EvaluationStarterProposal;
import com.comet.opik.api.resources.utils.TestUtils;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.hc.core5.http.HttpStatus;
import ru.vyarus.dropwizard.guice.test.ClientSupport;

import java.util.Map;
import java.util.UUID;

import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

public class EvaluationStartersResourceClient {

    private static final String RESOURCE_PATH = "%s/v1/private/evaluation-starters";
    private static final String INTERNAL_REPORT_PATH = "%s/v1/internal/evaluation-starters/builds/%s/report";

    private final ClientSupport client;
    private final String baseURI;

    public EvaluationStartersResourceClient(ClientSupport client) {
        this.client = client;
        this.baseURI = TestUtils.getBaseUrl(client);
    }

    public EvaluationStarterOffer getOffer(UUID projectId, String apiKey, String workspaceName) {
        try (var actualResponse = callGetOffer(projectId, apiKey, workspaceName)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
            return actualResponse.readEntity(EvaluationStarterOffer.class);
        }
    }

    public Response callGetOffer(UUID projectId, String apiKey, String workspaceName) {
        return request(target().queryParam("project_id", projectId), apiKey, workspaceName).get();
    }

    public EvaluationStarterGuide getGuide(UUID projectId, EvaluationStarter starter, String apiKey,
            String workspaceName) {
        try (var actualResponse = callGetGuide(projectId, starter.getId(), apiKey, workspaceName)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
            return actualResponse.readEntity(EvaluationStarterGuide.class);
        }
    }

    public Response callGetGuide(UUID projectId, String starterId, String apiKey, String workspaceName) {
        return request(target().path("guide").queryParam("project_id", projectId)
                .queryParam("starter_id", starterId), apiKey, workspaceName).get();
    }

    public void dismiss(UUID projectId, String apiKey, String workspaceName) {
        try (var actualResponse = callDismiss(projectId, apiKey, workspaceName)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
    }

    public Response callUndoDismissal(UUID projectId, String apiKey, String workspaceName) {
        return request(target().path("dismissal").queryParam("project_id", projectId), apiKey, workspaceName)
                .delete();
    }

    public Response callDismiss(UUID projectId, String apiKey, String workspaceName) {
        return request(target().path("dismissal").queryParam("project_id", projectId), apiKey, workspaceName)
                .put(Entity.json(""));
    }

    public EvaluationStarterBuild createFromProposal(EvaluationStarterProposal proposal, String apiKey,
            String workspaceName) {
        try (var actualResponse = callCreateFromProposal(proposal, apiKey, workspaceName)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
            return actualResponse.readEntity(EvaluationStarterBuild.class);
        }
    }

    public Response callCreateFromProposal(EvaluationStarterProposal proposal, String apiKey, String workspaceName) {
        return request(target().path("proposals"), apiKey, workspaceName).post(Entity.json(proposal));
    }

    public Response callCreateFromProposal(EvaluationStarterProposal proposal, String idempotencyKey, String apiKey,
            String workspaceName) {
        return request(target().path("proposals"), apiKey, workspaceName)
                .header("Idempotency-Key", idempotencyKey)
                .post(Entity.json(proposal));
    }

    public EvaluationStarterBuild startBuild(EvaluationStarterBuildRequest request, String apiKey,
            String workspaceName) {
        try (var actualResponse = callStartBuild(request, apiKey, workspaceName)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
            return actualResponse.readEntity(EvaluationStarterBuild.class);
        }
    }

    public Response callStartBuild(Map<String, String> body, String apiKey, String workspaceName) {
        return request(target().path("builds"), apiKey, workspaceName).post(Entity.json(body));
    }

    public Response callStartBuild(EvaluationStarterBuildRequest request, String apiKey, String workspaceName) {
        return request(target().path("builds"), apiKey, workspaceName).post(Entity.json(request));
    }

    public EvaluationStarterBuild getBuild(UUID id, String apiKey, String workspaceName) {
        try (var actualResponse = callGetBuild(id, apiKey, workspaceName)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
            return actualResponse.readEntity(EvaluationStarterBuild.class);
        }
    }

    public Response callGetBuild(UUID id, String apiKey, String workspaceName) {
        return request(target().path("builds").path(id.toString()), apiKey, workspaceName).get();
    }

    public EvaluationStarterBuild reportBuild(UUID id, EvaluationStarterBuildReport report, String apiKey,
            String workspaceName) {
        try (var actualResponse = callReportBuild(id, report, apiKey, workspaceName)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
            return actualResponse.readEntity(EvaluationStarterBuild.class);
        }
    }

    public Response callReportBuild(UUID id, EvaluationStarterBuildReport report, String apiKey,
            String workspaceName) {
        return request(client.target(INTERNAL_REPORT_PATH.formatted(baseURI, id)), apiKey, workspaceName)
                .post(Entity.json(report));
    }

    public Response callReportBuildOnPrivatePath(UUID id, EvaluationStarterBuildReport report, String apiKey,
            String workspaceName) {
        return request(target().path("builds").path(id.toString()).path("report"), apiKey, workspaceName)
                .post(Entity.json(report));
    }

    private WebTarget target() {
        return client.target(RESOURCE_PATH.formatted(baseURI));
    }

    private static jakarta.ws.rs.client.Invocation.Builder request(WebTarget target, String apiKey,
            String workspaceName) {
        return target.request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName);
    }
}
