package com.comet.opik.infrastructure.otlp;

import io.grpc.Status;
import lombok.experimental.UtilityClass;
import org.apache.hc.core5.http.HttpStatus;

@UtilityClass
class OtlpGrpcStatus {

    /**
     * The gRPC status the OTLP specification pairs with an HTTP status. The client retries {@code UNAVAILABLE} and
     * gives up on the others, as an OTLP/HTTP client does on the HTTP status.
     */
    static Status fromHttpStatus(int httpStatus) {
        return switch (httpStatus) {
            case HttpStatus.SC_BAD_REQUEST -> Status.INVALID_ARGUMENT;
            case HttpStatus.SC_UNAUTHORIZED -> Status.UNAUTHENTICATED;
            case HttpStatus.SC_PAYMENT_REQUIRED -> Status.RESOURCE_EXHAUSTED;
            case HttpStatus.SC_FORBIDDEN -> Status.PERMISSION_DENIED;
            case HttpStatus.SC_NOT_FOUND -> Status.NOT_FOUND;
            case HttpStatus.SC_CONFLICT -> Status.ABORTED;
            case HttpStatus.SC_TOO_MANY_REQUESTS, HttpStatus.SC_BAD_GATEWAY, HttpStatus.SC_SERVICE_UNAVAILABLE,
                    HttpStatus.SC_GATEWAY_TIMEOUT ->
                Status.UNAVAILABLE;
            default -> httpStatus < HttpStatus.SC_INTERNAL_SERVER_ERROR ? Status.INVALID_ARGUMENT : Status.INTERNAL;
        };
    }
}
