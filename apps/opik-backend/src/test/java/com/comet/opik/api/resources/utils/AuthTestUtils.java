package com.comet.opik.api.resources.utils;

import com.comet.opik.infrastructure.usagelimit.Quota;
import com.comet.opik.utils.JsonUtils;
import com.github.tomakehurst.wiremock.WireMockServer;
import jakarta.ws.rs.core.HttpHeaders;
import lombok.experimental.UtilityClass;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.comet.opik.infrastructure.auth.RequestContext.SESSION_COOKIE;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.forbidden;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

@UtilityClass
public class AuthTestUtils {

    public static String newWorkspaceAuthResponse(String user, String workspaceId) {
        return newWorkspaceAuthResponse(user, workspaceId, "", null);
    }

    public static String newWorkspaceAuthResponse(
            String user, String workspaceId, String workspaceName, List<Quota> quotas) {
        var response = new LinkedHashMap<String, Object>();
        response.put("user", user);
        response.put("workspaceId", workspaceId);
        response.put("workspaceName", workspaceName);
        response.put("quotas", quotas);
        return JsonUtils.writeValueAsString(response);
    }

    public static void mockTargetWorkspace(WireMockServer server, String apiKey, String workspaceName,
            String workspaceId, String user) {
        mockTargetWorkspace(server, apiKey, workspaceName, workspaceId, user, null);
    }

    /**
     * Stubs the auth call so it returns the caller's workspace permissions, the way the platform does. Pass
     * the granted permission names; anything omitted is simply absent, which is how a withheld permission
     * reaches the backend.
     */
    public static void mockTargetWorkspaceWithPermissions(WireMockServer server, String apiKey,
            String workspaceName, String workspaceId, String user, List<String> grantedPermissions) {
        mockTargetWorkspace(server, apiKey, workspaceName, workspaceId, user);

        server.stubFor(
                post(urlPathEqualTo("/opik/workspace-permissions"))
                        .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                        .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                        .willReturn(okJson(newPermissionsResponse(user, workspaceName, grantedPermissions))));
    }

    /**
     * The workspace permissions API answers what a caller may see, on its own endpoint per credential type.
     * The authentication response carries no permissions, so these stubs are what a test with the redaction
     * feature enabled needs in addition to the authentication stub.
     */
    private static String newPermissionsResponse(String user, String workspaceName,
            List<String> grantedPermissions) {
        var response = new LinkedHashMap<String, Object>();
        response.put("userName", user);
        response.put("workspaceName", workspaceName);
        response.put("permissions", grantedPermissions.stream()
                .map(name -> Map.of("permissionName", name, "permissionValue", "true"))
                .toList());
        return JsonUtils.writeValueAsString(response);
    }

    public static void mockTargetWorkspace(
            WireMockServer server, String apiKey, String workspaceName, String workspaceId, String user,
            List<Quota> quotas) {
        server.stubFor(
                post(urlPathEqualTo("/opik/auth"))
                        .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                        .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                        .withRequestBody(matchingJsonPath("$.path", matching("/v1/private/.*")))
                        .willReturn(okJson(AuthTestUtils.newWorkspaceAuthResponse(user, workspaceId, workspaceName,
                                quotas))));
    }

    public static void mockTargetWorkspaceDenyPermission(
            WireMockServer server, String apiKey, String workspaceName, String requiredPermission) {
        server.stubFor(
                post(urlPathEqualTo("/opik/auth"))
                        .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                        .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                        .withRequestBody(matchingJsonPath(
                                "$.requiredPermissions[?(@ == '%s')]".formatted(requiredPermission)))
                        .willReturn(forbidden()));
    }

    /**
     * The session-cookie counterpart of {@link #mockTargetWorkspaceWithPermissions}. Browser and OAuth callers
     * authenticate through {@code /opik/auth-session}, which returns the same permission set, so anything that
     * reads permissions has to be exercised on this path too and not only with an api key.
     */
    public static void mockSessionCookieTargetWorkspaceWithPermissions(WireMockServer server, String sessionToken,
            String workspaceName, String workspaceId, String user, List<String> grantedPermissions) {
        mockSessionCookieTargetWorkspace(server, sessionToken, workspaceName, workspaceId, user);

        server.stubFor(
                post(urlPathEqualTo("/opik/workspace-permissions-session"))
                        .withCookie(SESSION_COOKIE, equalTo(sessionToken))
                        .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                        .willReturn(okJson(newPermissionsResponse(user, workspaceName, grantedPermissions))));
    }

    public static void mockSessionCookieTargetWorkspace(WireMockServer server, String sessionToken,
            String workspaceName, String workspaceId, String user) {
        mockSessionCookieTargetWorkspace(server, sessionToken, workspaceName, workspaceId, user, null);
    }

    public static void mockSessionCookieTargetWorkspace(
            WireMockServer server, String sessionToken, String workspaceName, String workspaceId, String user,
            List<Quota> quotas) {
        server.stubFor(
                post(urlPathEqualTo("/opik/auth-session"))
                        .withCookie(SESSION_COOKIE, equalTo(sessionToken))
                        .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                        .withRequestBody(matchingJsonPath("$.path", matching("/v1/private/.*")))
                        .willReturn(okJson(AuthTestUtils.newWorkspaceAuthResponse(user, workspaceId, "",
                                quotas))));
    }

    /**
     * Makes the react service list the given workspaces, by id and name and in the map's iteration order, for the given
     * session, as both the workspaces the user joined and the ones they can open.
     */
    public static void mockSessionWorkspaces(WireMockServer server, String sessionToken,
            Map<String, String> workspaceNamesById) {
        mockSessionWorkspaces(server, sessionToken, workspaceNamesById, workspaceNamesById);
    }

    /**
     * Makes the react service list, for the given session, the workspaces the user joined and, separately, all the ones
     * they can open: the latter adds those of the organizations they administer.
     */
    public static void mockSessionWorkspaces(WireMockServer server, String sessionToken,
            Map<String, String> joinedWorkspaceNamesById, Map<String, String> accessibleWorkspaceNamesById) {
        stubSessionWorkspaceList(server, "/workspaces", sessionToken, joinedWorkspaceNamesById);
        stubSessionWorkspaceList(server, "/workspaces/lite", sessionToken, accessibleWorkspaceNamesById);
    }

    /** Like an older react service: lists the workspaces the user joined, and answers the lite list with the status. */
    public static void mockSessionWorkspacesWithoutLiteList(WireMockServer server, String sessionToken,
            Map<String, String> joinedWorkspaceNamesById, int liteListStatus) {
        stubSessionWorkspaceList(server, "/workspaces", sessionToken, joinedWorkspaceNamesById);
        server.stubFor(get(urlPathEqualTo("/workspaces/lite"))
                .atPriority(1)
                .withCookie(SESSION_COOKIE, equalTo(sessionToken))
                .willReturn(aResponse().withStatus(liteListStatus)));
    }

    private static void stubSessionWorkspaceList(WireMockServer server, String path, String sessionToken,
            Map<String, String> workspaceNamesById) {
        var workspaces = workspaceNamesById.entrySet().stream()
                .map(entry -> Map.of("workspaceId", entry.getKey(), "workspaceName", entry.getValue(),
                        "default", false))
                .toList();
        server.stubFor(get(urlPathEqualTo(path))
                .atPriority(1)
                .withCookie(SESSION_COOKIE, equalTo(sessionToken))
                .willReturn(okJson(JsonUtils.writeValueAsString(workspaces))));
    }

    /** The platform's answer on whether the workspace's organization has a feature, guardrails for the guardrails tests. */
    public static void mockWorkspaceFeature(WireMockServer server, String apiKey, String workspaceName, String feature,
            boolean enabled) {
        server.stubFor(post(urlPathEqualTo("/opik/workspace-features"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                .willReturn(okJson("{\"workspaceName\":\"%s\",\"features\":{\"%s\":%s}}"
                        .formatted(workspaceName, feature, enabled))));
    }
}
