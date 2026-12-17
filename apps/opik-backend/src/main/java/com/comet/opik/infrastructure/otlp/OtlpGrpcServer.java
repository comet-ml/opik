package com.comet.opik.infrastructure.otlp;

import com.comet.opik.infrastructure.JacksonConfig;
import com.comet.opik.infrastructure.OtlpGrpcConfig;
import io.dropwizard.lifecycle.Managed;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Runs the OTLP gRPC server on its own port when {@code otlpGrpc.enabled} is set. Plaintext HTTP/2: TLS ends at the
 * ingress or load balancer in front, as for the HTTP connector.
 * <p>
 * {@link ExportAdmissionInterceptor} admits at most {@code otlpGrpc.maxConcurrentExports} calls at once and rejects the
 * rest with {@code RESOURCE_EXHAUSTED}, so nothing queues. Admitted calls run on virtual threads, the entry point's own
 * executor, which blocks while the span chain runs on {@code Offload.virtualThreads()}, as a resource method does on a
 * Jetty thread. The largest message is {@code jacksonConfig.maxRequestSizeBytes}, the HTTP endpoint's limit.
 */
@Slf4j
@Singleton
@EagerSingleton
public class OtlpGrpcServer implements Managed {

    private final OtlpGrpcConfig config;
    private final JacksonConfig jacksonConfig;
    private final OpenTelemetryGrpcService traceService;

    private ExecutorService executor;
    private Server server;

    @Inject
    OtlpGrpcServer(@NonNull @Config("otlpGrpc") OtlpGrpcConfig config,
            @NonNull @Config("jacksonConfig") JacksonConfig jacksonConfig,
            @NonNull OpenTelemetryGrpcService traceService) {
        this.config = config;
        this.jacksonConfig = jacksonConfig;
        this.traceService = traceService;
    }

    @Override
    public void start() {
        if (!config.isEnabled()) {
            log.info("OTLP gRPC server disabled");
            return;
        }
        executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("otlp-grpc-", 0).factory());
        ServerInterceptor captureMetadata = new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
                    Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                return Contexts.interceptCall(
                        Context.current().withValue(OpenTelemetryGrpcService.METADATA, headers), call, headers, next);
            }
        };
        int maxMessageSize = (int) Math.min(jacksonConfig.getMaxRequestSizeBytes(), Integer.MAX_VALUE);
        try {
            server = Grpc.newServerBuilderForPort(config.getPort(), InsecureServerCredentials.create())
                    .executor(executor)
                    .maxInboundMessageSize(maxMessageSize)
                    .addService(ServerInterceptors.intercept(traceService, captureMetadata,
                            new ExportAdmissionInterceptor(config.getMaxConcurrentExports())))
                    .build()
                    .start();
        } catch (IOException exception) {
            executor.shutdownNow();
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
        executor.shutdownNow();
        log.info("OTLP gRPC server stopped");
    }
}
