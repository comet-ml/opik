package com.comet.opik.domain;

import com.comet.opik.infrastructure.CipxTokenValidationConfig;
import com.comet.opik.infrastructure.CostIntelligenceSkillsConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.glassfish.jersey.client.ClientProperties;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.net.URI;

/**
 * Forwards the fixed set of skill library and skill review calls to cost-api, which owns that data. The cost-api base
 * URL is the one the CIPX device token validation uses. Paths are relative to the skills path; responses come back as is.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class CostIntelligenceSkillsClient {

    private static final String SKILLS_PATH = "/v1/private/ai-spend/skills";

    private final @NonNull Client client;
    private final @NonNull @Config("cipxTokenValidation") CipxTokenValidationConfig costApi;
    private final @NonNull @Config("costIntelligenceSkills") CostIntelligenceSkillsConfig config;

    public Response get(@NonNull String path, String authorization, String workspace) {
        return request(path, authorization, workspace).get();
    }

    public Response post(@NonNull String path, @NonNull byte[] body, String authorization, String workspace) {
        // Bytes, so the JSON goes out as is rather than being serialized again.
        return request(path, authorization, workspace)
                .post(Entity.entity(body, MediaType.APPLICATION_JSON_TYPE));
    }

    private Invocation.Builder request(String path, String authorization, String workspace) {
        var builder = client.target(URI.create(StringUtils.stripEnd(costApi.getUrl(), "/") + SKILLS_PATH + path))
                .request(MediaType.APPLICATION_JSON)
                .property(ClientProperties.CONNECT_TIMEOUT, (int) config.connectTimeout().toMilliseconds())
                .property(ClientProperties.READ_TIMEOUT, (int) config.readTimeout().toMilliseconds());
        if (authorization != null) {
            builder.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        if (workspace != null) {
            builder.header(RequestContext.WORKSPACE_HEADER, workspace);
        }
        return builder;
    }
}
