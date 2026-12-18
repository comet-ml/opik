package com.comet.opik.infrastructure.otlp;

import com.comet.opik.infrastructure.JacksonConfig;
import com.comet.opik.infrastructure.OtlpGrpcConfig;
import com.comet.opik.utils.Offload;
import io.dropwizard.lifecycle.Managed;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Runs the OTLP gRPC server on its own port when {@code otlpGrpc.enabled} is set. Plaintext HTTP/2: TLS ends at the
 * ingress or load balancer in front, as for the HTTP connector.
 * <p>
 * {@link ExportAdmissionInterceptor} admits at most {@code otlpGrpc.maxConcurrentExports} calls at once and rejects the
 * rest with {@code UNAVAILABLE}, so nothing queues. {@link AuthenticationInterceptor} then authenticates the call from
 * its headers, so a call without a valid key gives its permit back before the server reads its message. A connection
 * lives at most {@code otlpGrpc.maxConnectionAge}, then its calls get {@code otlpGrpc.maxConnectionAgeGrace} to finish
 * before it closes, so a stalled call holds its permit for a bounded time. gRPC's work runs on
 * {@code Offload.virtualThreads()}, the request scheduler the HTTP resources' chains share, and no call blocks a thread
 * of it while its spans are stored. The largest message is the smaller of {@code jacksonConfig.maxRequestSizeBytes}
 * and {@code jacksonConfig.maxDocumentLength}, the HTTP endpoint's limits.
 */
@Slf4j
@Singleton
@EagerSingleton
public class OtlpGrpcServer implements Managed {

    private final OtlpGrpcConfig config;
    private final JacksonConfig jacksonConfig;
    private final OpenTelemetryGrpcResource traceService;
    private final AuthenticationInterceptor authenticationInterceptor;

    private Server server;

    @Inject
    OtlpGrpcServer(@NonNull @Config("otlpGrpc") OtlpGrpcConfig config,
            @NonNull @Config("jacksonConfig") JacksonConfig jacksonConfig,
            @NonNull OpenTelemetryGrpcResource traceService,
            @NonNull AuthenticationInterceptor authenticationInterceptor) {
        this.config = config;
        this.jacksonConfig = jacksonConfig;
        this.traceService = traceService;
        this.authenticationInterceptor = authenticationInterceptor;
    }

    @Override
    public void start() {
        if (!config.isEnabled()) {
            log.info("OTLP gRPC server disabled");
            return;
        }
        // gRPC checks the decompressed message, so it also takes maxDocumentLength, as the HTTP protobuf reader does
        long maxDocumentLength = jacksonConfig.getMaxDocumentLength() > 0
                ? jacksonConfig.getMaxDocumentLength()
                : Long.MAX_VALUE;
        int maxMessageSize = (int) Math.min(Math.min(jacksonConfig.getMaxRequestSizeBytes(), maxDocumentLength),
                Integer.MAX_VALUE);
        try {
            server = NettyServerBuilder.forPort(config.getPort(), InsecureServerCredentials.create())
                    .executor(OtlpGrpcServer::dispatch)
                    .maxInboundMessageSize(maxMessageSize)
                    .maxConnectionAge(config.getMaxConnectionAge().toMilliseconds(), TimeUnit.MILLISECONDS)
                    .maxConnectionAgeGrace(config.getMaxConnectionAgeGrace().toMilliseconds(), TimeUnit.MILLISECONDS)
                    // The last interceptor runs first: admission, then authentication
                    .addService(ServerInterceptors.intercept(traceService, authenticationInterceptor,
                            new ExportAdmissionInterceptor(config.getMaxConcurrentExports())))
                    .build()
                    .start();
        } catch (IOException exception) {
            throw new UncheckedIOException("Failed to start the OTLP gRPC server on port '%d'"
                    .formatted(config.getPort()), exception);
        }
        log.info("OTLP gRPC server listening on port '{}'", server.getPort());
    }

    @Override
    public void stop() throws InterruptedException {
        if (server == null) {
            return;
        }
        long timeoutMillis = config.getShutdownTimeout().toMilliseconds();
        server.shutdown();
        if (!server.awaitTermination(timeoutMillis, TimeUnit.MILLISECONDS)) {
            log.warn("OTLP gRPC server did not finish in-flight exports in time, cancelling them, timeout '{}' ms",
                    timeoutMillis);
            server.shutdownNow();
            server.awaitTermination(timeoutMillis, TimeUnit.MILLISECONDS);
        }
        log.info("OTLP gRPC server stopped");
    }

    /**
     * Runs gRPC's work on the request scheduler, as a resource chain runs. A task the scheduler rejects, once its queue
     * is full, starts on a virtual thread of its own instead: gRPC drops a rejected task, and one of them may be the
     * close that gives the call's admission permit back.
     */
    private static void dispatch(Runnable task) {
        try {
            Offload.virtualThreads().schedule(task);
        } catch (RejectedExecutionException exception) {
            log.warn("Request scheduler full, running an OTLP gRPC task on its own virtual thread");
            Thread.ofVirtual().name("otlp-grpc-overflow").start(task);
        }
    }
}
