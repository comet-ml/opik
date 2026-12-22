package com.comet.opik.api.resources.utils.resources;

import com.comet.opik.api.Dashboard;
import com.comet.opik.api.Dashboard.DashboardPage;
import com.comet.opik.api.DashboardScope;
import com.comet.opik.api.DashboardUpdate;
import com.comet.opik.api.DashboardWidgetQueryRequest;
import com.comet.opik.api.filter.DashboardFilter;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.utils.JsonUtils;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import lombok.RequiredArgsConstructor;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.http.HttpStatus;
import ru.vyarus.dropwizard.guice.test.ClientSupport;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

@RequiredArgsConstructor
public class DashboardResourceClient {

    private static final String RESOURCE_PATH = "%s/v1/private/dashboards";

    private final ClientSupport client;
    private final String baseURI;

    public UUID create(String apiKey, String workspaceName) {
        var dashboard = createPartialDashboard().build();
        return create(dashboard, apiKey, workspaceName);
    }

    public UUID create(Dashboard dashboard, String apiKey, String workspaceName) {
        try (var response = callCreate(dashboard, apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
            return TestUtils.getIdFromLocation(response.getLocation());
        }
    }

    public Response callCreate(Dashboard dashboard, String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(dashboard));
    }

    public Dashboard createAndGet(String apiKey, String workspaceName) {
        var dashboard = createPartialDashboard().build();
        return createAndGet(dashboard, apiKey, workspaceName);
    }

    public Dashboard createAndGet(Dashboard dashboard, String apiKey, String workspaceName) {
        var id = create(dashboard, apiKey, workspaceName);
        return get(id, apiKey, workspaceName, HttpStatus.SC_OK);
    }

    public Dashboard get(UUID id, String apiKey, String workspaceName, int expectedStatus) {
        try (var response = callGet(id, apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(expectedStatus);
            if (expectedStatus == HttpStatus.SC_OK) {
                return response.readEntity(Dashboard.class);
            }
            return null;
        }
    }

    public Response callGet(UUID id, String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get();
    }

    public Response callRunWidgetQuery(UUID id, String widgetId, DashboardWidgetQueryRequest request, String apiKey,
            String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .path(id.toString())
                .path("widgets")
                .path(widgetId)
                .path("query")
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(request));
    }

    public DashboardPage find(String apiKey, String workspaceName, int page, int size, String name,
            int expectedStatus) {
        return find(apiKey, workspaceName, page, size, name, null, expectedStatus);
    }

    public DashboardPage find(String apiKey, String workspaceName, int page, int size, String name,
            List<SortingField> sorting, int expectedStatus) {
        return find(apiKey, workspaceName, page, size, name, sorting, null, expectedStatus);
    }

    public DashboardPage find(String apiKey, String workspaceName, int page, int size, String name,
            List<SortingField> sorting, List<DashboardFilter> filters, int expectedStatus) {
        return find(apiKey, workspaceName, page, size, name, null, sorting, filters, expectedStatus);
    }

    public DashboardPage find(String apiKey, String workspaceName, int page, int size, String name,
            UUID projectId, List<SortingField> sorting, List<DashboardFilter> filters, int expectedStatus) {
        return find(apiKey, workspaceName, page, size, name, projectId, null, sorting, filters, expectedStatus);
    }

    public DashboardPage find(String apiKey, String workspaceName, int page, int size, String name,
            UUID projectId, Set<UUID> ids, List<SortingField> sorting, List<DashboardFilter> filters,
            int expectedStatus) {
        var target = client.target(RESOURCE_PATH.formatted(baseURI))
                .queryParam("page", page)
                .queryParam("size", size);

        if (name != null) {
            target = target.queryParam("name", name);
        }

        if (projectId != null) {
            target = target.queryParam("project_id", projectId);
        }

        if (ids != null) {
            target = target.queryParam("dashboard_ids", JsonUtils.writeValueAsString(ids));
        }

        if (CollectionUtils.isNotEmpty(sorting)) {
            target = target.queryParam("sorting", TestUtils.toURLEncodedQueryParam(sorting));
        }

        if (CollectionUtils.isNotEmpty(filters)) {
            target = target.queryParam("filters", TestUtils.toURLEncodedQueryParam(filters));
        }

        try (var response = target.request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {
            assertThat(response.getStatus()).isEqualTo(expectedStatus);
            if (expectedStatus == HttpStatus.SC_OK) {
                return response.readEntity(DashboardPage.class);
            }
            return null;
        }
    }

    public int callFindWithIds(String apiKey, String workspaceName, String idsQueryParam) {
        try (var response = client.target(RESOURCE_PATH.formatted(baseURI))
                .queryParam("dashboard_ids", idsQueryParam)
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {
            return response.getStatus();
        }
    }

    public DashboardPage getProjectDashboards(UUID projectId, String apiKey, String workspaceName,
            int page, int size, String name, List<SortingField> sorting, List<DashboardFilter> filters) {
        var target = client.target("%s/v1/private/projects/%s/dashboards".formatted(baseURI, projectId))
                .queryParam("page", page)
                .queryParam("size", size);

        if (name != null) {
            target = target.queryParam("name", name);
        }

        if (CollectionUtils.isNotEmpty(sorting)) {
            target = target.queryParam("sorting", TestUtils.toURLEncodedQueryParam(sorting));
        }

        if (CollectionUtils.isNotEmpty(filters)) {
            target = target.queryParam("filters", TestUtils.toURLEncodedQueryParam(filters));
        }

        try (var response = target.request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(DashboardPage.class);
        }
    }

    public void update(UUID id, DashboardUpdate update, String apiKey, String workspaceName, int expectedStatus) {
        try (var response = callUpdate(id, update, apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(expectedStatus);
        }
    }

    public Dashboard updateAndGet(UUID id, DashboardUpdate update, String apiKey, String workspaceName) {
        try (var response = callUpdate(id, update, apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(Dashboard.class);
        }
    }

    public Response callUpdate(UUID id, DashboardUpdate update, String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .method("PATCH", Entity.json(update));
    }

    public void delete(UUID id, String apiKey, String workspaceName) {
        delete(id, apiKey, workspaceName, HttpStatus.SC_NO_CONTENT);
    }

    public void delete(UUID id, String apiKey, String workspaceName, int expectedStatus) {
        try (var response = callDelete(id, apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(expectedStatus);
        }
    }

    public Response callDelete(UUID id, String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .delete();
    }

    public void batchDelete(Set<UUID> ids, String apiKey, String workspaceName) {
        batchDelete(ids, apiKey, workspaceName, HttpStatus.SC_NO_CONTENT);
    }

    public void batchDelete(Set<UUID> ids, String apiKey, String workspaceName, int expectedStatus) {
        try (var response = callBatchDelete(ids, apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(expectedStatus);
        }
    }

    public Response callBatchDelete(Set<UUID> ids, String apiKey, String workspaceName) {
        var batchDelete = com.comet.opik.api.BatchDelete.builder()
                .ids(ids)
                .build();
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .path("delete-batch")
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(batchDelete));
    }

    public Dashboard.DashboardBuilder createPartialDashboard() {
        return DashboardTestDataFactory.createPartialDashboard(DashboardScope.WORKSPACE);
    }
}
