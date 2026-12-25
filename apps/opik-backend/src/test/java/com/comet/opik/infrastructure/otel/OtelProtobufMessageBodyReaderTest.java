package com.comet.opik.infrastructure.otel;

import com.comet.opik.infrastructure.JacksonConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.metrics.IngestionSizeGuardMetrics;
import com.google.protobuf.ByteString;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import jakarta.inject.Provider;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.UriInfo;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.annotation.Annotation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@DisplayName("OtelProtobufMessageBodyReader")
class OtelProtobufMessageBodyReaderTest {

    private final IngestionSizeGuardMetrics sizeGuardMetrics = mock(IngestionSizeGuardMetrics.class);
    private final UriInfo uriInfo = mock(UriInfo.class);
    private final Provider<RequestContext> requestContext = RequestContext::new;

    private final ExportTraceServiceRequest request = ExportTraceServiceRequest.newBuilder()
            .addResourceSpans(ResourceSpans.newBuilder()
                    .addScopeSpans(ScopeSpans.newBuilder()
                            .addSpans(Span.newBuilder()
                                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                                    .setTraceId(ByteString.copyFrom(RandomUtils.secure().randomBytes(16)))
                                    .setSpanId(ByteString.copyFrom(RandomUtils.secure().randomBytes(8))))))
            .build();

    @Test
    @DisplayName("a body over maxDocumentLength answers 413 and records a protobuf document-length rejection")
    void bodyOverTheCapIsRejectedAndRecorded() {
        var reader = reader(request.getSerializedSize() - 1);

        var actualException = catchThrowableOfType(ClientErrorException.class, () -> read(reader));

        assertThat(actualException.getResponse().getStatus()).isEqualTo(413);
        assertThat(actualException.getMessage()).isEqualTo(IngestionSizeGuardMetrics.PAYLOAD_TOO_LARGE_MESSAGE);
        verify(sizeGuardMetrics).recordProtobufDocumentLengthRejection(uriInfo, requestContext);
    }

    @Test
    @DisplayName("a body of exactly maxDocumentLength parses and records no rejection")
    void bodyAtTheCapParses() throws IOException {
        var reader = reader(request.getSerializedSize());

        var actualRequest = read(reader);

        assertThat(actualRequest).isEqualTo(request);
        verifyNoInteractions(sizeGuardMetrics);
    }

    private OtelProtobufMessageBodyReader<ExportTraceServiceRequest> reader(long maxDocumentLength) {
        var jacksonConfig = JacksonConfig.builder().maxDocumentLength(maxDocumentLength).build();
        return new OtelProtobufMessageBodyReader<>(jacksonConfig, sizeGuardMetrics, requestContext, () -> uriInfo);
    }

    private ExportTraceServiceRequest read(OtelProtobufMessageBodyReader<ExportTraceServiceRequest> reader)
            throws IOException {
        return reader.readFrom(ExportTraceServiceRequest.class, ExportTraceServiceRequest.class,
                new Annotation[0], MediaType.valueOf("application/x-protobuf"), new MultivaluedHashMap<>(),
                new ByteArrayInputStream(request.toByteArray()));
    }
}
