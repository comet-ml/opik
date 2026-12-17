package com.comet.opik.infrastructure.otlp;

import com.google.protobuf.Any;
import com.google.protobuf.Duration;
import com.google.rpc.Code;
import com.google.rpc.RetryInfo;
import com.google.rpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.protobuf.StatusProto;
import lombok.experimental.UtilityClass;

@UtilityClass
class OtlpRetryInfo {

    /**
     * {@code UNAVAILABLE} with the delay as {@code RetryInfo}, which an OTLP exporter waits before it retries, as an
     * OTLP/HTTP client does on a 429.
     */
    static StatusRuntimeException unavailable(String description, long retryDelaySeconds) {
        var retryInfo = RetryInfo.newBuilder()
                .setRetryDelay(Duration.newBuilder().setSeconds(retryDelaySeconds))
                .build();
        return StatusProto.toStatusRuntimeException(Status.newBuilder()
                .setCode(Code.UNAVAILABLE_VALUE)
                .setMessage(description)
                .addDetails(Any.pack(retryInfo))
                .build());
    }
}
