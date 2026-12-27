package com.comet.opik.domain;

import com.comet.opik.api.TraceDetails;
import com.comet.opik.infrastructure.auth.WorkspaceInfo;
import com.google.common.net.UrlEscapers;
import com.google.inject.ImplementedBy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Builds the frontend location an SDK link points to. Each method returns a path relative to the host the link was
 * opened on: the browser resolves it against the same origin, so the response never names a host.
 * <p>
 * An SDK link carries an id but not its workspace, so the id is resolved in the workspaces of the signed-in user, and
 * the workspace segment of the location comes from that same list.
 */
@ImplementedBy(RedirectServiceImpl.class)
public interface RedirectService {

    String projectRedirectUrl(UUID traceId, List<WorkspaceInfo> workspaces, String opikBEPath);

    String datasetRedirectUrl(UUID datasetId, List<WorkspaceInfo> workspaces, String opikBEPath);

    String experimentsRedirectUrl(UUID datasetId, UUID experimentId, List<WorkspaceInfo> workspaces,
            String opikBEPath);

    String optimizationsRedirectUrl(UUID datasetId, UUID optimizationId, List<WorkspaceInfo> workspaces,
            String opikBEPath);
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class RedirectServiceImpl implements RedirectService {

    private static final String TRACE_REDIRECT_URL = "%s/%s/projects/%s/traces?tab=logs&logsType=traces&trace=%s";
    private static final String DATASET_REDIRECT_URL = "%s/%s/datasets/%s/items";
    private static final String EXPERIMENT_REDIRECT_URL = "%s/%s/experiments/%s/compare?experiments=%s";
    private static final String OPTIMIZATION_REDIRECT_URL = "%s/%s/optimizations/%s/compare?optimizations=%s";

    private static final String API_SEGMENT = "/api";
    private static final String UNEXPECTED_OPIK_URL = "Unexpected Opik URL in path parameter";
    // Zero or more segments of unreserved or percent-encoded characters, such as "" or "/opik"
    private static final Pattern FRONTEND_BASE_PATH = Pattern
            .compile("(/(?!\\.{1,2}(?:/|$))(?:[A-Za-z0-9._~-]|%[0-9A-Fa-f]{2})+)*");

    private final @NonNull TraceService traceService;
    private final @NonNull DatasetService datasetService;

    @Override
    public String projectRedirectUrl(@NonNull UUID traceId, @NonNull List<WorkspaceInfo> workspaces,
            @NonNull String opikBEPath) {
        var workspaceNames = workspaceNamesById(workspaces);
        TraceDetails traceDetails = traceService.getTraceDetailsById(traceId, workspaceNames.keySet()).block();

        return TRACE_REDIRECT_URL.formatted(frontendBasePath(opikBEPath),
                pathSegment(workspaceNames.get(traceDetails.workspaceId())), traceDetails.projectId(), traceId);
    }

    @Override
    public String datasetRedirectUrl(@NonNull UUID datasetId, @NonNull List<WorkspaceInfo> workspaces,
            @NonNull String opikBEPath) {
        String workspaceName = datasetWorkspaceName(datasetId, workspaces);

        return DATASET_REDIRECT_URL.formatted(frontendBasePath(opikBEPath), pathSegment(workspaceName), datasetId);
    }

    @Override
    public String experimentsRedirectUrl(@NonNull UUID datasetId, @NonNull UUID experimentId,
            @NonNull List<WorkspaceInfo> workspaces, @NonNull String opikBEPath) {
        String workspaceName = datasetWorkspaceName(datasetId, workspaces);

        var experimentIdEncoded = URLEncoder.encode("[\"%s\"]".formatted(experimentId), StandardCharsets.UTF_8);
        return EXPERIMENT_REDIRECT_URL.formatted(frontendBasePath(opikBEPath), pathSegment(workspaceName),
                datasetId, experimentIdEncoded);
    }

    @Override
    public String optimizationsRedirectUrl(@NonNull UUID datasetId, @NonNull UUID optimizationId,
            @NonNull List<WorkspaceInfo> workspaces, @NonNull String opikBEPath) {
        String workspaceName = datasetWorkspaceName(datasetId, workspaces);

        var optimizationIdEncoded = URLEncoder.encode("[\"%s\"]".formatted(optimizationId), StandardCharsets.UTF_8);
        return OPTIMIZATION_REDIRECT_URL.formatted(frontendBasePath(opikBEPath), pathSegment(workspaceName),
                datasetId, optimizationIdEncoded);
    }

    private String datasetWorkspaceName(UUID datasetId, List<WorkspaceInfo> workspaces) {
        var workspaceNames = workspaceNamesById(workspaces);
        return workspaceNames.get(datasetService.findWorkspaceIdByDatasetId(datasetId, workspaceNames.keySet()));
    }

    private static Map<String, String> workspaceNamesById(List<WorkspaceInfo> workspaces) {
        return workspaces.stream()
                .collect(Collectors.toUnmodifiableMap(WorkspaceInfo::id, WorkspaceInfo::name, (first, _) -> first));
    }

    /**
     * The frontend base path from the Opik URL an SDK link carries: the path before its {@code /api} segment, for
     * example {@code /opik} for {@code https://host/opik/api} and empty for {@code http://localhost:5173/api}. Only
     * the path is kept; the scheme and host are dropped.
     */
    private static String frontendBasePath(String opikUrl) {
        String path = rawPath(opikUrl);
        int apiIndex = apiSegmentIndex(path);
        if (apiIndex < 0) {
            throw new BadRequestException(UNEXPECTED_OPIK_URL);
        }
        String basePath = path.substring(0, apiIndex);
        if (!FRONTEND_BASE_PATH.matcher(basePath).matches()) {
            throw new BadRequestException(UNEXPECTED_OPIK_URL);
        }
        return basePath;
    }

    private static String rawPath(String opikUrl) {
        try {
            return Optional.ofNullable(new URI(opikUrl).getRawPath()).orElse("");
        } catch (URISyntaxException exception) {
            throw new BadRequestException(UNEXPECTED_OPIK_URL, exception);
        }
    }

    private static int apiSegmentIndex(String path) {
        int index = path.indexOf(API_SEGMENT);
        while (index >= 0) {
            int end = index + API_SEGMENT.length();
            if (end == path.length() || path.charAt(end) == '/') {
                return index;
            }
            index = path.indexOf(API_SEGMENT, end);
        }
        return -1;
    }

    private static String pathSegment(String value) {
        return UrlEscapers.urlPathSegmentEscaper().escape(value);
    }
}
