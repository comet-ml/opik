package com.comet.opik.domain;

import com.fasterxml.uuid.Generators;
import com.fasterxml.uuid.impl.TimeBasedEpochGenerator;
import com.google.protobuf.ByteString;
import io.opentelemetry.proto.trace.v1.Span;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class OpenTelemetrySpanLinkerTest {

    private static final TimeBasedEpochGenerator UUID_V7_GENERATOR = Generators.timeBasedEpochGenerator();

    private final ByteString otelTraceId = ByteString.copyFrom(RandomUtils.insecure().randomBytes(16));

    @Test
    void linksDescendantsListedBeforeTheirAncestorToItsTrace() {
        var existingTraceId = UUID_V7_GENERATOR.generate();
        var root = parsed(span(null), OpikIdAttributes.builder().traceId(existingTraceId).build(), null);
        var child = parsed(span(root.span()), OpikIdAttributes.NONE, null);
        var grandchild = parsed(span(child.span()), OpikIdAttributes.NONE, null);
        var spans = List.of(grandchild, child, root);

        var linker = OpenTelemetrySpanLinker.of(spans);

        var mappedTraceId = UUID_V7_GENERATOR.generate();
        var opikSpans = spans.stream()
                .map(span -> OpenTelemetryMapper.toOpikSpan(span.span(), span.opikIds(), mappedTraceId, null))
                .toList();
        var expectedRoot = opikSpans.getLast();
        var expectedChild = opikSpans.get(1).toBuilder()
                .traceId(existingTraceId)
                .parentSpanId(expectedRoot.id())
                .build();
        var expectedGrandchild = opikSpans.getFirst().toBuilder()
                .traceId(existingTraceId)
                .parentSpanId(expectedChild.id())
                .build();
        assertThat(linker.link(opikSpans)).containsExactly(expectedGrandchild, expectedChild, expectedRoot);
        assertThat(linker.attachedOtelTraceIds()).isEqualTo(Set.of(otelTraceId));
    }

    @Test
    void namesDescendantsListedBeforeTheirAncestorWithItsProject() {
        var projectName = RandomStringUtils.secure().nextAlphanumeric(20);
        var root = parsed(span(null), OpikIdAttributes.NONE, projectName);
        var child = parsed(span(root.span()), OpikIdAttributes.NONE, null);
        var grandchild = parsed(span(child.span()), OpikIdAttributes.NONE, null);
        var unrelated = parsed(span(null), OpikIdAttributes.NONE, null);

        var projectNames = OpenTelemetrySpanLinker.projectNames(List.of(grandchild, child, unrelated, root));

        assertThat(Arrays.asList(projectNames)).containsExactly(projectName, projectName, null, projectName);
    }

    private ParsedOtelSpan parsed(Span span, OpikIdAttributes opikIds, String projectName) {
        return ParsedOtelSpan.builder().span(span).opikIds(opikIds).projectName(projectName).build();
    }

    private Span span(Span parent) {
        var builder = Span.newBuilder()
                .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                .setTraceId(otelTraceId)
                .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L);
        if (parent != null) {
            builder.setParentSpanId(parent.getSpanId());
        }
        return builder.build();
    }
}
