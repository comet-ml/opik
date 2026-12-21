package com.comet.opik.domain;

import com.comet.opik.infrastructure.CipxTokenValidationConfig;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import org.apache.commons.lang3.StringUtils;
import org.glassfish.jersey.client.ClientProperties;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.net.URI;
import java.nio.charset.StandardCharsets;

/**
 * Forwards the fixed set of skill library and skill review calls to cost-api, which owns that data. The cost-api base
 * URL is the one the CIPX device token validation uses.
 */
@Singleton
public class CostIntelligenceSkillsClient {

    private static final String SKILLS_PATH = "/v1/private/ai-spend/skills";
    private static final int CONNECT_TIMEOUT_MILLIS = 5_000;
    private static final int READ_TIMEOUT_MILLIS = 30_000;

    private final Client client;
    private final CipxTokenValidationConfig config;

    // Hand-written rather than Lombok's: image builds do not read lombok.config, so a generated constructor would
    // lose the @Config qualifier.
    @Inject
    public CostIntelligenceSkillsClient(@NonNull Client client,
            @NonNull @Config("cipxTokenValidation") CipxTokenValidationConfig config) {
        this.client = client;
        this.config = config;
    }

    /** GETs {@code path} (relative to the skills path), returning cost-api's response as is. */
    public Response get(@NonNull String path, String authorization, String workspace) {
        return request(path, authorization, workspace).get();
    }

    /** POSTs {@code body} to {@code path} (relative to the skills path), returning cost-api's response as is. */
    public Response post(@NonNull String path, @NonNull String body, String authorization, String workspace) {
        // Bytes, so the JSON text goes out as is rather than being serialized again as a JSON string.
        return request(path, authorization, workspace)
                .post(Entity.entity(body.getBytes(StandardCharsets.UTF_8), MediaType.APPLICATION_JSON_TYPE));
    }

    private Invocation.Builder request(String path, String authorization, String workspace) {
        var builder = client.target(URI.create(StringUtils.stripEnd(config.getUrl(), "/") + SKILLS_PATH + path))
                .request(MediaType.APPLICATION_JSON)
                .property(ClientProperties.CONNECT_TIMEOUT, CONNECT_TIMEOUT_MILLIS)
                .property(ClientProperties.READ_TIMEOUT, READ_TIMEOUT_MILLIS);
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        if (workspace != null) {
            builder.header("Comet-Workspace", workspace);
        }
        return builder;
    }
}
