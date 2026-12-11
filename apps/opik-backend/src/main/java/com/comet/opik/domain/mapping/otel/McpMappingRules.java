package com.comet.opik.domain.mapping.otel;

import com.comet.opik.domain.SpanType;
import com.comet.opik.domain.mapping.OpenTelemetryMappingRule;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import java.util.List;
import java.util.Optional;

/**
 * Mapping rules for the Model Context Protocol (MCP) semantic conventions: the MCP and JSON-RPC attributes of MCP
 * client and server spans describe the call, so they are metadata rather than the tool's input.
 *
 * @see <a href="https://opentelemetry.io/docs/specs/semconv/gen-ai/mcp/">OTel MCP semantic conventions</a>
 */
@UtilityClass
public final class McpMappingRules {

    public static final String SOURCE = "MCP";

    public static final String METHOD_NAME_ATTR = "mcp.method.name";

    private static final String TOOLS_CALL_METHOD = "tools/call";

    private static final List<OpenTelemetryMappingRule> RULES = List.of(
            OpenTelemetryMappingRule.builder()
                    .rule(METHOD_NAME_ATTR).source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("mcp.session.id").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("mcp.protocol.version").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.METADATA)
                    .build(),
            OpenTelemetryMappingRule.builder()
                    .rule("mcp.resource.uri").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.METADATA)
                    .build(),
            OpenTelemetryMappingRule.builder()
                    .rule("jsonrpc.request.id").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.METADATA)
                    .build(),
            OpenTelemetryMappingRule.builder()
                    .rule("jsonrpc.protocol.version").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("rpc.status_code").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.METADATA)
                    .build());

    public static List<OpenTelemetryMappingRule> getRules() {
        return RULES;
    }

    /**
     * The span type an {@code mcp.method.name} value implies: MCP tool calls are compatible with GenAI
     * {@code execute_tool} spans, but instrumentations only recommend {@code gen_ai.operation.name} on them.
     */
    public static Optional<SpanType> spanTypeOf(@NonNull String methodName) {
        return TOOLS_CALL_METHOD.equals(methodName.strip()) ? Optional.of(SpanType.tool) : Optional.empty();
    }
}
