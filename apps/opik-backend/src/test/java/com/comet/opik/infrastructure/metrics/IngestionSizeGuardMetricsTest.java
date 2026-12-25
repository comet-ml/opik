package com.comet.opik.infrastructure.metrics;

import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import org.apache.commons.lang3.RandomStringUtils;
import org.glassfish.jersey.server.ExtendedUriInfo;
import org.glassfish.jersey.uri.UriTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.comet.opik.infrastructure.metrics.IngestionSizeGuardMetrics.GUARD_DOCUMENT_LENGTH;
import static com.comet.opik.infrastructure.metrics.IngestionSizeGuardMetrics.GUARD_STRING_LENGTH;
import static com.comet.opik.infrastructure.metrics.IngestionSizeGuardMetrics.GUARD_UNCLASSIFIED;
import static com.comet.opik.infrastructure.metrics.IngestionSizeGuardMetrics.classifyStreamConstraint;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("IngestionSizeGuardMetrics")
class IngestionSizeGuardMetricsTest {

    // Literals, not the class's constants: dashboards filter on these values, so a rename must fail here
    @Test
    @DisplayName("a protobuf document-length rejection counts one protobuf_parser/document_length rejection")
    void protobufDocumentLengthRejection() {
        var reader = InMemoryMetricReader.create();
        var metrics = new IngestionSizeGuardMetrics(
                SdkMeterProvider.builder().registerMetricReader(reader).build().get("ingestion_size_guard"));
        var uriInfo = mock(ExtendedUriInfo.class);
        when(uriInfo.getMatchedTemplates()).thenReturn(
                List.of(new UriTemplate("/traces"), new UriTemplate("/v1/private/otel/v1")));
        var workspaceId = RandomStringUtils.secure().nextAlphanumeric(20);
        var workspaceName = RandomStringUtils.secure().nextAlphanumeric(20);
        var requestContext = new RequestContext();
        requestContext.setWorkspaceId(workspaceId);
        requestContext.setWorkspaceName(workspaceName);

        metrics.recordProtobufDocumentLengthRejection(uriInfo, () -> requestContext);

        var actualRejections = reader.collectAllMetrics().stream()
                .filter(metric -> metric.getName().equals("ingestion_size_guard_rejections_total"))
                .flatMap(metric -> metric.getLongSumData().getPoints().stream())
                .collect(Collectors.toMap(LongPointData::getAttributes, LongPointData::getValue));
        var expectedAttributes = Attributes.builder()
                .put(AttributeKey.stringKey("component"), "protobuf_parser")
                .put(AttributeKey.stringKey("guard"), "document_length")
                .put(AttributeKey.stringKey("endpoint"), "/v1/private/otel/v1/traces")
                .put(AttributeKey.stringKey("workspace_id"), workspaceId)
                .put(AttributeKey.stringKey("workspace_name"), workspaceName)
                .build();
        assertThat(actualRejections).isEqualTo(Map.of(expectedAttributes, 1L));
    }

    @Test
    @DisplayName("document-length overrun maps to document_length")
    void documentLength() {
        var exception = new StreamConstraintsException(
                "Document length (300000000) exceeds the maximum allowed (268435456, from "
                        + "`StreamReadConstraints.getMaxDocumentLength()`)");

        assertThat(classifyStreamConstraint(exception)).isEqualTo(GUARD_DOCUMENT_LENGTH);
    }

    @Test
    @DisplayName("string-length overrun maps to string_length")
    void stringLength() {
        var exception = new StreamConstraintsException(
                "String value length (200000000) exceeds the maximum allowed (104857600, from "
                        + "`StreamReadConstraints.getMaxStringLength()`)");

        assertThat(classifyStreamConstraint(exception)).isEqualTo(GUARD_STRING_LENGTH);
    }

    @Test
    @DisplayName("an unrecognized constraint message falls back to unclassified rather than guessing")
    void unknownMessage() {
        assertThat(classifyStreamConstraint(new StreamConstraintsException("Number value length exceeds limit")))
                .isEqualTo(GUARD_UNCLASSIFIED);
    }

    @Test
    @DisplayName("a null message falls back to unclassified")
    void nullMessage() {
        assertThat(classifyStreamConstraint(new StreamConstraintsException(null)))
                .isEqualTo(GUARD_UNCLASSIFIED);
    }

    // Real-parse tests: drive actual Jackson past the caps so a future Jackson message reword breaks
    // these instead of silently collapsing the dashboard breakdown to unclassified (see the note
    // on classifyStreamConstraint).

    @Test
    @DisplayName("real Jackson document-length overrun classifies as document_length")
    void realDocumentLengthOverrun() {
        ObjectMapper mapper = new ObjectMapper();
        JsonUtils.applyStreamReadConstraints(mapper, 100 * 1024 * 1024, 1024L); // 1KB doc cap
        StringBuilder doc = new StringBuilder("{");
        for (int i = 0; doc.length() < 200 * 1024; i++) {
            if (i > 0) {
                doc.append(',');
            }
            doc.append("\"k").append(i).append("\":").append(i);
        }
        doc.append('}');

        Throwable thrown = catchThrowable(
                () -> mapper.readTree(new ByteArrayInputStream(doc.toString().getBytes(StandardCharsets.UTF_8))));

        assertThat(thrown).isInstanceOf(StreamConstraintsException.class);
        assertThat(classifyStreamConstraint((StreamConstraintsException) thrown)).isEqualTo(GUARD_DOCUMENT_LENGTH);
    }

    @Test
    @DisplayName("real Jackson string-length overrun classifies as string_length")
    void realStringLengthOverrun() {
        ObjectMapper mapper = new ObjectMapper();
        JsonUtils.applyStreamReadConstraints(mapper, 1024, -1L); // 1KB string cap, unlimited doc
        String oneHugeString = "{\"v\":\"" + "a".repeat(2048) + "\"}";

        Throwable thrown = catchThrowable(
                () -> mapper.readTree(new ByteArrayInputStream(oneHugeString.getBytes(StandardCharsets.UTF_8))));

        assertThat(thrown).isInstanceOf(StreamConstraintsException.class);
        assertThat(classifyStreamConstraint((StreamConstraintsException) thrown)).isEqualTo(GUARD_STRING_LENGTH);
    }
}
