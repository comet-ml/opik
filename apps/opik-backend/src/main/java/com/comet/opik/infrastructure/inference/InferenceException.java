package com.comet.opik.infrastructure.inference;

import lombok.Getter;
import lombok.NonNull;

import java.io.IOException;
import java.time.Duration;

/**
 * A failed opik-inference call: the service's error envelope, or a local stand-in for a transport error or a body that
 * doesn't parse ({@code upstream_error}, retryable, as in the Python client).
 * <p>
 * The service's own message can quote the request (e.g. a validation error on an item), so it is kept out of
 * {@link #getMessage()} and must never be logged.
 */
@Getter
public class InferenceException extends RuntimeException {

    static final Duration MAX_RETRY_AFTER = Duration.ofSeconds(30);
    /** A local code, not the service's: the call's deadline passed before an attempt could start. */
    public static final String OUT_OF_TIME = "out_of_time";
    /**
     * A local code, not the service's: this instance already has {@code maxConcurrentDecides} decide calls in flight.
     * Retryable, so the call tries again after a backoff.
     */
    public static final String CLIENT_BUSY = "client_busy";

    private final @NonNull String code;
    private final boolean retryable;
    private final int httpStatus;
    /** Null when the response had no usable {@code Retry-After}. */
    private final Duration retryAfter;
    private final String serviceMessage;

    InferenceException(@NonNull String code, boolean retryable, int httpStatus, Duration retryAfter,
            String serviceMessage, Throwable cause) {
        super("opik-inference call failed, code '%s', status '%s'".formatted(code, httpStatus), cause);
        this.code = code;
        this.retryable = retryable;
        this.httpStatus = httpStatus;
        this.retryAfter = retryAfter;
        this.serviceMessage = serviceMessage;
    }

    public boolean isQuotaExceeded() {
        return InferenceErrorCode.QUOTA_EXCEEDED.getValue().equals(code);
    }

    public boolean isSchemaViolation() {
        return InferenceErrorCode.SCHEMA_VIOLATION.getValue().equals(code);
    }

    public boolean isDeadlineExceeded() {
        return InferenceErrorCode.DEADLINE_EXCEEDED.getValue().equals(code);
    }

    public boolean isUnauthorized() {
        return InferenceErrorCode.UNAUTHORIZED.getValue().equals(code);
    }

    public boolean isOutOfTime() {
        return OUT_OF_TIME.equals(code);
    }

    /**
     * Whether the service refused this request for good: a code it marks not retryable, about the request rather than
     * about this deployment. A 401 is this deployment's credential, and a verdict this client reached on its own (out
     * of time, a redirect, a body over the cap) is no answer at all, so neither is a refusal: the same request may
     * well be taken once the deployment is fixed.
     */
    public boolean isRefusal() {
        return !retryable
                && !isOutOfTime()
                && !isUnauthorized()
                && !InferenceErrorCode.UPSTREAM_ERROR.getValue().equals(code);
    }

    /**
     * A known code's retryability comes from the code, as in the Python client; a code this client doesn't know yet
     * falls back to the envelope's own flag. A 401 is {@code unauthorized} whatever its body: a proxy in front of the
     * service answers it with text or HTML of its own.
     */
    static InferenceException fromResponse(int httpStatus, String retryAfterHeader, byte[] body) {
        var retryAfter = parseRetryAfter(retryAfterHeader);
        ErrorEnvelope envelope = null;
        Exception parseFailure = null;
        try {
            envelope = InferenceJson.MAPPER.readValue(body, ErrorEnvelope.class);
        } catch (IOException | RuntimeException exception) {
            parseFailure = exception;
        }
        if (httpStatus == InferenceErrorCode.UNAUTHORIZED.getHttpStatus()) {
            var serviceMessage = envelope != null && envelope.error() != null ? envelope.error().message() : null;
            return new InferenceException(InferenceErrorCode.UNAUTHORIZED.getValue(), false, httpStatus, retryAfter,
                    serviceMessage, null);
        }
        if (envelope == null) {
            return upstreamError(httpStatus, retryAfter, parseFailure);
        }
        var error = envelope.error();
        var retryable = InferenceErrorCode.find(error.code())
                .map(InferenceErrorCode::isRetryable)
                .orElse(error.retryable());
        return new InferenceException(error.code(), retryable, httpStatus, retryAfter, error.message(), null);
    }

    static InferenceException upstreamError(int httpStatus, Duration retryAfter, Throwable cause) {
        return new InferenceException(InferenceErrorCode.UPSTREAM_ERROR.getValue(), true, httpStatus, retryAfter,
                null, cause);
    }

    static InferenceException outOfTime() {
        return new InferenceException(OUT_OF_TIME, false, 0, null, null, null);
    }

    static InferenceException clientBusy() {
        return new InferenceException(CLIENT_BUSY, true, 0, null, null, null);
    }

    static InferenceException transport(@NonNull Throwable cause) {
        return upstreamError(InferenceErrorCode.UPSTREAM_ERROR.getHttpStatus(), null, cause);
    }

    /** Seconds, capped at 30 s. An HTTP-date or anything else unparseable is ignored, as in the Python client. */
    static Duration parseRetryAfter(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        double seconds;
        try {
            seconds = Double.parseDouble(header.trim());
        } catch (NumberFormatException exception) {
            return null;
        }
        if (!Double.isFinite(seconds) || seconds < 0) {
            return null;
        }
        return Duration.ofNanos((long) (Math.min(seconds, MAX_RETRY_AFTER.toSeconds()) * 1e9));
    }
}
