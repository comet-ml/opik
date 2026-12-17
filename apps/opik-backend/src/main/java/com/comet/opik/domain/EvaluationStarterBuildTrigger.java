package com.comet.opik.domain;

import com.comet.opik.api.EvaluationStarter;
import com.comet.opik.infrastructure.EvaluationStartersConfig;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.Builder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.hc.client5.http.ConnectTimeoutException;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Asks the Platform to start a starter build on the Ollie pod. The Platform checks the organization's Ollie
 * credits and routes to the pod; the build reports back on its own.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class EvaluationStarterBuildTrigger {

    static final String OUT_OF_CREDITS = "out_of_credits";
    static final String DID_NOT_START = "did_not_start";

    // Failures to connect: the request never left, so the Platform cannot have started the build.
    private static final List<Class<? extends Throwable>> NEVER_SENT = List.of(ConnectException.class,
            ConnectTimeoutException.class, UnknownHostException.class, NoRouteToHostException.class);

    private final @NonNull Client httpClient;
    private final @NonNull @Config("evaluationStarters") EvaluationStartersConfig config;

    @Builder(toBuilder = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Request(@NonNull UUID buildId, @NonNull UUID projectId, @NonNull String workspaceId,
            EvaluationStarter starterId, String goal, int maxCases) {
    }

    /** Whether a failed call broke before it connected, so the Platform never saw the request. */
    static boolean neverSent(@NonNull Throwable failure) {
        return NEVER_SENT.stream().anyMatch(cause -> ExceptionUtils.indexOfType(failure, cause) >= 0);
    }

    /** The reason the build did not start, or empty when the Platform accepted it. */
    Optional<String> trigger(@NonNull Request request) {
        try (Response response = httpClient.target(config.triggerUrl())
                .request(MediaType.APPLICATION_JSON)
                .post(Entity.json(request))) {
            if (response.getStatus() == Response.Status.PAYMENT_REQUIRED.getStatusCode()) {
                return Optional.of(OUT_OF_CREDITS);
            }
            if (response.getStatus() >= 300) {
                log.warn("Evaluation starter build trigger was refused, build '{}', status '{}'", request.buildId(),
                        response.getStatus());
                return Optional.of(DID_NOT_START);
            }
            return Optional.empty();
        } catch (ProcessingException exception) {
            if (neverSent(exception)) {
                log.warn("Evaluation starter build trigger did not reach the Platform, build '{}'", request.buildId(),
                        exception);
                return Optional.of(DID_NOT_START);
            }
            // The Platform may have started the build before the call broke. The build stays in progress, so its
            // report still lands; without one it times out.
            log.warn("Evaluation starter build trigger got no answer from the Platform, build '{}'", request.buildId(),
                    exception);
            return Optional.empty();
        }
    }
}
