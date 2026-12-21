package com.comet.opik.api.resources.utils.resources;

import com.comet.opik.api.CountResponse;
import com.comet.opik.api.DeleteIdsHolder;
import com.comet.opik.api.Optimization;
import com.comet.opik.api.OptimizationStatus;
import com.comet.opik.api.OptimizationStudioConfig;
import com.comet.opik.api.OptimizationUpdate;
import com.comet.opik.api.filter.Filter;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.JsonUtils;
import com.google.common.net.HttpHeaders;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Response;
import lombok.RequiredArgsConstructor;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.RandomUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.HttpStatus;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import uk.co.jemos.podam.api.PodamFactory;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@RequiredArgsConstructor
public class OptimizationResourceClient {

    private static final String RESOURCE_PATH = "%s/v1/private/optimizations";

    private final ClientSupport client;
    private final String baseURI;
    private final PodamFactory podamFactory;

    public Optimization.OptimizationBuilder createPartialOptimization() {
        return podamFactory.manufacturePojo(Optimization.class).toBuilder()
                .status(OptimizationStatus.INITIALIZED)
                .projectId(null)
                .projectName(null)
                .numTrials(0L)
                .feedbackScores(null)
                .experimentScores(null)
                .studioConfig(null)
                .baselineObjectiveScore(null)
                .bestObjectiveScore(null)
                .baselineDuration(null)
                .bestDuration(null)
                .baselineCost(null)
                .bestCost(null)
                .totalOptimizationCost(null);
    }

    /**
     * A random Studio config whose model parameters are ones the Studio runner passes on, as the Studio UI saves them;
     * opikApiKey is left out, as it's populated server-side.
     */
    public OptimizationStudioConfig createStudioConfig() {
        var config = podamFactory.manufacturePojo(OptimizationStudioConfig.class);
        var parameters = JsonUtils.getJsonNodeFromString("""
                {"temperature": %s, "max_completion_tokens": %d, "custom_parameters": {"thinking": {"level": "low"}}}"""
                .formatted(RandomUtils.secure().randomDouble(0, 1), RandomUtils.secure().randomInt(1, 4096)));
        return config.toBuilder()
                .llmModel(config.llmModel().toBuilder().parameters(parameters).build())
                .opikApiKey(null)
                .build();
    }

    public UUID create(Optimization optimization, String apiKey, String workspaceName) {
        return create(optimization, apiKey, workspaceName, null);
    }

    public UUID create(Optimization optimization, String apiKey, String workspaceName, String opikApiKey) {
        var requestBuilder = client.target(RESOURCE_PATH.formatted(baseURI))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName);

        if (StringUtils.isNotBlank(opikApiKey)) {
            requestBuilder = requestBuilder.header(RequestContext.OPIK_API_KEY, opikApiKey);
        }

        try (var response = requestBuilder.post(Entity.json(optimization))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
            return TestUtils.getIdFromLocation(response.getLocation());
        }
    }

    public UUID upsert(Optimization optimization, String apiKey, String workspaceName) {
        try (var response = client.target(RESOURCE_PATH.formatted(baseURI))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .put(Entity.json(optimization))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
            return TestUtils.getIdFromLocation(response.getLocation());
        }
    }

    public UUID create(String apiKey, String workspaceName) {
        var optimization = createPartialOptimization().build();
        return create(optimization, apiKey, workspaceName);
    }

    public Optimization get(UUID id, String apiKey, String workspaceName, int expectedStatus) {
        try (var response = client.target(RESOURCE_PATH.formatted(baseURI))
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get()) {
            assertThat(response.getStatus()).isEqualTo(expectedStatus);

            if (expectedStatus == HttpStatus.SC_OK) {
                return response.readEntity(Optimization.class);
            }

            return null;
        }
    }

    public Optimization.OptimizationPage find(String apiKey, String workspaceName, int page, int size,
            UUID datasetId, String name, Boolean datasetDeleted, int expectedStatus) {
        return find(apiKey, workspaceName, page, size, datasetId, name, datasetDeleted, null, expectedStatus);
    }

    public Optimization.OptimizationPage find(String apiKey, String workspaceName, int page, int size,
            UUID datasetId, String name, Boolean datasetDeleted, List<? extends Filter> filters, int expectedStatus) {
        WebTarget webTarget = client.target(RESOURCE_PATH.formatted(baseURI))
                .queryParam("page", page)
                .queryParam("size", size);

        if (datasetId != null) {
            webTarget = webTarget.queryParam("dataset_id", datasetId);
        }

        if (name != null) {
            webTarget = webTarget.queryParam("name", name);
        }

        if (datasetDeleted != null) {
            webTarget = webTarget.queryParam("dataset_deleted", datasetDeleted);
        }

        if (CollectionUtils.isNotEmpty(filters)) {
            webTarget = webTarget.queryParam("filters", TestUtils.toURLEncodedQueryParam(filters));
        }

        try (var response = webTarget
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get()) {

            assertThat(response.getStatus()).isEqualTo(expectedStatus);

            return response.readEntity(Optimization.OptimizationPage.class);
        }
    }

    public void delete(Set<UUID> ids, String apiKey, String workspaceName) {
        try (var response = client.target(RESOURCE_PATH.formatted(baseURI))
                .path("delete")
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(new DeleteIdsHolder(ids)))) {
            assertThat(response.getStatus()).isEqualTo(204);
        }
    }

    public void update(UUID id, OptimizationUpdate update, String apiKey, String workspaceName, int expectedStatus) {
        try (var response = client.target(RESOURCE_PATH.formatted(baseURI))
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .put(Entity.json(update))) {

            assertThat(response.getStatus()).isEqualTo(expectedStatus);
        }
    }

    public com.comet.opik.api.OptimizationStudioLog getStudioLogs(UUID id, String apiKey, String workspaceName,
            int expectedStatus) {
        try (var response = client.target(RESOURCE_PATH.formatted(baseURI))
                .path("studio")
                .path(id.toString())
                .path("logs")
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get()) {

            assertThat(response.getStatus()).isEqualTo(expectedStatus);

            if (expectedStatus == HttpStatus.SC_OK) {
                return response.readEntity(com.comet.opik.api.OptimizationStudioLog.class);
            }

            return null;
        }
    }

    public Optimization.OptimizationPage findByProject(UUID projectId, String apiKey, String workspaceName,
            int page, int size, UUID datasetId, String name, Boolean datasetDeleted, int expectedStatus) {
        WebTarget webTarget = client
                .target("%s/v1/private/projects/%s/optimizations".formatted(baseURI, projectId))
                .queryParam("page", page)
                .queryParam("size", size);

        if (datasetId != null) {
            webTarget = webTarget.queryParam("dataset_id", datasetId);
        }

        if (name != null) {
            webTarget = webTarget.queryParam("name", name);
        }

        if (datasetDeleted != null) {
            webTarget = webTarget.queryParam("dataset_deleted", datasetDeleted);
        }

        try (var response = webTarget
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get()) {

            assertThat(response.getStatus()).isEqualTo(expectedStatus);

            return response.readEntity(Optimization.OptimizationPage.class);
        }
    }

    public CountResponse count(String apiKey, String workspaceName, Map<String, Object> queryParams,
            int expectedStatus) {
        return count(client.target(RESOURCE_PATH.formatted(baseURI)).path("count"), apiKey, workspaceName,
                queryParams, expectedStatus);
    }

    public CountResponse countByProject(UUID projectId, String apiKey, String workspaceName,
            Map<String, Object> queryParams, int expectedStatus) {
        return count(client.target("%s/v1/private/projects/%s/optimizations/count".formatted(baseURI, projectId)),
                apiKey, workspaceName, queryParams, expectedStatus);
    }

    private CountResponse count(WebTarget webTarget, String apiKey, String workspaceName,
            Map<String, Object> queryParams, int expectedStatus) {
        for (var queryParam : queryParams.entrySet()) {
            webTarget = webTarget.queryParam(queryParam.getKey(), queryParam.getValue());
        }

        try (var response = webTarget
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get()) {

            assertThat(response.getStatus()).isEqualTo(expectedStatus);

            return response.readEntity(CountResponse.class);
        }
    }

    public Response callCreate(Optimization optimization, String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(optimization));
    }

    public Response callUpsert(Optimization optimization, String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .put(Entity.json(optimization));
    }

    public Response callGet(UUID id, String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get();
    }

    public Response callFind(String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get();
    }

    public Response callDelete(Set<UUID> ids, String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .path("delete")
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(new DeleteIdsHolder(ids)));
    }

    public Response callUpdate(UUID id, OptimizationUpdate update, String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .put(Entity.json(update));
    }

    public Response callGetStudioLogs(UUID id, String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .path("studio")
                .path(id.toString())
                .path("logs")
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get();
    }

    public Response callCount(String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .path("count")
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get();
    }

    public Response callCountByProject(UUID projectId, String apiKey, String workspaceName) {
        return client.target("%s/v1/private/projects/%s/optimizations/count".formatted(baseURI, projectId))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get();
    }

    public Response callFindByProject(UUID projectId, String apiKey, String workspaceName) {
        return client.target("%s/v1/private/projects/%s/optimizations".formatted(baseURI, projectId))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get();
    }
}
