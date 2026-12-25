package com.comet.opik.infrastructure.otlp;

import io.grpc.ForwardingServerCall;
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Admits at most {@code otlpGrpc.maxConcurrentExports} calls at once and answers {@code UNAVAILABLE} to the
 * next ones right away, before authentication and before the server asks for their message. So a burst of calls,
 * authenticated or not, takes no heap and no queue slot beyond the admitted calls, and the client retries the rejected
 * export later.
 * <p>
 * A call holds its permit from the moment its headers arrive until the server closes it, or until the client cancels
 * it, which also stops the call's storage ({@link OpenTelemetryGrpcResource}). The permit goes back before the status
 * is sent, so the client's next call finds it free.
 */
@Slf4j
class ExportAdmissionInterceptor implements ServerInterceptor {

    private final Semaphore permits;

    ExportAdmissionInterceptor(int maxConcurrentExports) {
        this.permits = new Semaphore(maxConcurrentExports);
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
            ServerCallHandler<ReqT, RespT> next) {
        if (!permits.tryAcquire()) {
            log.debug("Rejected OTLP gRPC call over the concurrent exports limit, method '{}'",
                    call.getMethodDescriptor().getFullMethodName());
            call.close(Status.UNAVAILABLE.withDescription("Too many concurrent exports, retry later"),
                    new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        var released = new AtomicBoolean();
        Runnable release = () -> {
            if (released.compareAndSet(false, true)) {
                permits.release();
            }
        };
        ServerCall<ReqT, RespT> releasingCall = new ForwardingServerCall.SimpleForwardingServerCall<>(call) {
            @Override
            public void close(Status status, Metadata trailers) {
                release.run();
                super.close(status, trailers);
            }
        };
        ServerCall.Listener<ReqT> listener;
        try {
            listener = next.startCall(releasingCall, headers);
        } catch (RuntimeException exception) {
            release.run();
            throw exception;
        }
        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(listener) {
            @Override
            public void onCancel() {
                release.run();
                super.onCancel();
            }
        };
    }
}
