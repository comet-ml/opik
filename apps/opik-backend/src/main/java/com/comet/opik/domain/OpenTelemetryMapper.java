package com.comet.opik.domain;

import com.comet.opik.api.ErrorInfo;
import com.comet.opik.api.Project;
import com.comet.opik.api.Source;
import com.comet.opik.api.Span.SpanBuilder;
import com.comet.opik.domain.mapping.OpenTelemetryEventsMapper;
import com.comet.opik.domain.mapping.OpenTelemetryLinksMapper;
import com.comet.opik.domain.mapping.OpenTelemetryMappingRuleFactory;
import com.comet.opik.domain.mapping.otel.GenAIMappingRules;
import com.comet.opik.domain.mapping.otel.GeneralMappingRules;
import com.comet.opik.domain.mapping.otel.McpMappingRules;
import com.comet.opik.domain.mapping.otel.ProviderResolvers;
import com.comet.opik.domain.retention.RetentionUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.InstrumentationScope;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.Span;
import io.opentelemetry.proto.trace.v1.Status;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.binary.Hex;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.comet.opik.domain.mapping.OpenTelemetryEventsMapper.processEvents;
import static com.comet.opik.domain.mapping.OpenTelemetryLinksMapper.processLinks;
import static com.comet.opik.domain.mapping.OpenTelemetryMappingUtils.extractCost;
import static com.comet.opik.domain.mapping.OpenTelemetryMappingUtils.extractTags;
import static com.comet.opik.domain.mapping.OpenTelemetryMappingUtils.extractToJsonColumn;
import static com.comet.opik.domain.mapping.OpenTelemetryMappingUtils.extractTtftMillis;
import static com.comet.opik.domain.mapping.OpenTelemetryMappingUtils.extractUsageField;
import static com.comet.opik.domain.mapping.OpenTelemetryMappingUtils.storageKey;

@UtilityClass
@Slf4j
public class OpenTelemetryMapper {

    /**
     * Converts an OpenTelemetry Span into an Opik Span. Despite similar conceptually, but require some translation
     * of concepts, especially around ids.
     * <p>
     * We will be linking this span to a given Opik traceId precalculated with the closest timestamp we could get for
     * it. We can extract the timestamp from this traceId and use into spanId otel -> opik conversion, so all span ids
     * for the trace can be predictable, but using the same reference timestamp.
     *
     * @param otelSpan        an OpenTelemetry Span
     * @param opikIds         the span's Opik id attributes, see {@link #extractOpikIdAttributes}
     * @param opikTraceId     the Opik UUID to be used for this span
     * @param integrationName the detected (if any) integration name
     * @return a converted Opik Span
     */
    public static com.comet.opik.api.Span toOpikSpan(@NonNull Span otelSpan, @NonNull OpikIdAttributes opikIds,
            UUID opikTraceId, String integrationName) {
        return toOpikSpan(otelSpan, opikIds, opikTraceId, integrationName,
                explicitMetadataKeys(otelSpan.getAttributesList()));
    }

    /**
     * As {@link #toOpikSpan(Span, OpikIdAttributes, UUID, String)}, for a span with resource and scope attributes
     * placed before its own (see {@link #withLeadingAttributes}).
     *
     * @param explicitMetadataKeys the {@code opik.metadata.*} keys the received span sets itself, see
     *                             {@link #explicitMetadataKeys}
     */
    public static com.comet.opik.api.Span toOpikSpan(@NonNull Span otelSpan, @NonNull OpikIdAttributes opikIds,
            UUID opikTraceId, String integrationName, @NonNull Set<String> explicitMetadataKeys) {
        var traceTimestamp = extractTimestampFromUUIDv7(opikTraceId);

        var startTimeMs = Duration.ofNanos(otelSpan.getStartTimeUnixNano()).toMillis();
        var endTimeMs = Duration.ofNanos(otelSpan.getEndTimeUnixNano()).toMillis();

        var otelSpanId = otelSpan.getSpanId();

        // Check for opik.trace_id, opik.span_id, and opik.parent_span_id override attributes.
        // When present, these connect the span to an existing OPIK trace/span as-is (no ID conversion).
        // opik.span_id is typically set by the SDK's OpikSpanProcessor, which mints a UUIDv7 per span and
        // chains it via opik.parent_span_id so descendants of an attached subtree stay properly linked.
        var opikSpanId = opikIds.spanId() != null
                ? opikIds.spanId()
                : convertOtelIdToUUIDv7(otelSpanId.toByteArray(), traceTimestamp);

        UUID effectiveTraceId;
        UUID opikParentSpanId;

        if (opikIds.traceId() != null) {
            effectiveTraceId = opikIds.traceId();
            // When opik.trace_id is set, use opik.parent_span_id if available, otherwise null
            // (span connects directly to the trace as a root span)
            opikParentSpanId = opikIds.parentSpanId();
        } else {
            if (opikIds.parentSpanId() != null) {
                log.warn("Span '{}' has '{}' without '{}', ignoring parent span ID override",
                        otelSpan.getName(), GeneralMappingRules.OPIK_PARENT_SPAN_ID_ATTR,
                        GeneralMappingRules.OPIK_TRACE_ID_ATTR);
            }
            effectiveTraceId = opikTraceId;
            var otelParentSpanId = otelSpan.getParentSpanId();
            // Some instrumentations set parent_span_id to the 16-byte trace id to mean "top-level span".
            // Converting it yields a dangling UUID that doesn't match the Redis-mapped trace id, so
            // treat it as a root span.
            boolean parentIsTraceId = !otelParentSpanId.isEmpty()
                    && otelParentSpanId.equals(otelSpan.getTraceId());
            // The parent id comes from the client and can name the span itself: such a span is a root span too
            boolean parentIsItself = otelParentSpanId.equals(otelSpanId);
            opikParentSpanId = (otelParentSpanId.isEmpty() || parentIsTraceId || parentIsItself)
                    ? null
                    : convertOtelIdToUUIDv7(otelParentSpanId.toByteArray(), traceTimestamp);
        }
        // Likewise for opik.parent_span_id naming the span's own opik.span_id
        if (opikSpanId.equals(opikParentSpanId)) {
            opikParentSpanId = null;
        }

        var spanBuilder = com.comet.opik.api.Span.builder()
                .id(opikSpanId)
                .traceId(effectiveTraceId)
                .parentSpanId(opikParentSpanId)
                .name(otelSpan.getName())
                .type(SpanType.general)
                .source(Source.SDK)
                .startTime(Instant.ofEpochMilli(startTimeMs))
                .endTime(Instant.ofEpochMilli(endTimeMs))
                .environment(extractOpikEnvironment(otelSpan).orElse(null));

        List<Span.Event> events = otelSpan.getEventsList();
        enrichSpanWithAttributes(spanBuilder, otelSpan.getAttributesList(), integrationName, events,
                otelSpan.getName(), otelSpan.getLinksList(), explicitMetadataKeys,
                Hex.encodeHexString(otelSpan.getTraceId().toByteArray()),
                Hex.encodeHexString(otelSpanId.toByteArray()));

        extractErrorInfo(otelSpan).ifPresent(spanBuilder::errorInfo);

        return spanBuilder.build();
    }

    /**
     * Extracts whats relevant from the messy KeyValues list adding the values into input/output/metadata/model/usage.
     *
     * @param spanBuilder the span builder where we will be injecting the extracted values
     * @param attributes the list of span attributes extracted from the otel payload
     * @param integrationName the name of the integration sending the spans (can be empty)
     * @param events the list of events extracted from the otel payload
     */
    public static void enrichSpanWithAttributes(SpanBuilder spanBuilder, List<KeyValue> attributes,
            String integrationName, List<Span.Event> events) {
        enrichSpanWithAttributes(spanBuilder, attributes, integrationName, events, null);
    }

    private static final String CLAUDE_CODE_LLM_SPAN = "claude_code.llm_request";
    private static final String NEW_CONTEXT_ATTR = "new_context";

    /** The API limit on {@code environment} for traces and spans. */
    public static final int ENVIRONMENT_MAX_LENGTH = 150;
    private static final List<String> ENVIRONMENT_ATTRS = List.of(
            GeneralMappingRules.OPIK_ENVIRONMENT_ATTR,
            GeneralMappingRules.DEPLOYMENT_ENVIRONMENT_NAME_ATTR,
            GeneralMappingRules.DEPLOYMENT_ENVIRONMENT_ATTR);

    private static final String OPIK_PREFIX = "opik.";
    private static final String OPIK_METADATA_PREFIX = "opik.metadata.";
    private static final String OTEL_SCOPE_NAME_ATTR = "otel.scope.name";
    private static final String OTEL_SCOPE_VERSION_ATTR = "otel.scope.version";

    /**
     * Metadata keys holding the span's own OpenTelemetry trace and span ids, as lowercase hex like the ids of
     * {@link OpenTelemetryLinksMapper}. The Opik ids derive from them one way, so these keys are how a user finds a
     * trace or span by the id their OTel tooling shows: the trace and span search covers metadata.
     */
    static final String OTEL_TRACE_ID_METADATA_KEY = "otel.trace_id";
    static final String OTEL_SPAN_ID_METADATA_KEY = "otel.span_id";

    // Reserved metadata keys that must not be overwritten by user-supplied JSON merged from opik.metadata.
    private static final Set<String> RESERVED_METADATA_KEYS = Set.of("thread_id", "integration", "server.address");

    /**
     * Namespaced metadata keys Opik acts on. Resource attributes, which apply to every span of the service, are
     * copied only when namespaced and not one of these, so that they can't change how a span is processed: the
     * Google pricing variant, the agent-run marker that retypes a span, and the stored span events and links. Plain keys
     * Opik acts on (thread_id, integration, cipx, ...) are excluded by the namespace rule. The OTel id keys are skipped
     * too: a resource value would replace the real ids on every span of the service.
     */
    private static final Set<String> RESOURCE_SKIPPED_METADATA_KEYS = Set.of(
            GeneralMappingRules.SERVER_ADDRESS_ATTR,
            GenAIMappingRules.OPERATION_NAME_ATTR,
            OpenTelemetryEventsMapper.METADATA_EVENTS_KEY,
            OpenTelemetryLinksMapper.METADATA_LINKS_KEY,
            OTEL_TRACE_ID_METADATA_KEY,
            OTEL_SPAN_ID_METADATA_KEY);

    /**
     * Same as {@link #enrichSpanWithAttributes(SpanBuilder, List, String, List)} but with the OTEL
     * span name, used for span-name-aware routing (e.g. Claude Code's {@code new_context} maps to
     * input only on {@code claude_code.llm_request} spans).
     *
     * @param spanName the OTEL span name (may be null)
     */
    public static void enrichSpanWithAttributes(SpanBuilder spanBuilder, List<KeyValue> attributes,
            String integrationName, List<Span.Event> events, String spanName) {
        enrichSpanWithAttributes(spanBuilder, attributes, integrationName, events, spanName, List.of(),
                explicitMetadataKeys(attributes), null, null);
    }

    /**
     * @param otelTraceId the span's OTel trace id as lowercase hex, stored under {@link #OTEL_TRACE_ID_METADATA_KEY};
     *                    null to store none
     * @param otelSpanId  the span's OTel span id as lowercase hex, stored under {@link #OTEL_SPAN_ID_METADATA_KEY};
     *                    null to store none
     */
    private static void enrichSpanWithAttributes(SpanBuilder spanBuilder, List<KeyValue> attributes,
            String integrationName, List<Span.Event> events, String spanName, List<Span.Link> links,
            Set<String> explicitMetadataKeys, String otelTraceId, String otelSpanId) {
        Map<String, Integer> usage = new HashMap<>();
        ObjectNode input = JsonUtils.createObjectNode();
        ObjectNode output = JsonUtils.createObjectNode();
        ObjectNode metadata = JsonUtils.createObjectNode();
        Set<String> tags = new HashSet<>();
        // Claude Code spans carry a lot of session/config attributes that aren't input. For that
        // integration the default bucket for unmapped attributes is metadata (not input), so only
        // the explicitly promoted content attributes land in input/output/usage.
        // Decided per span by name (not from the batch-level integrationName below): a single OTLP
        // batch can mix scopes from more than one integration, so gating this on the batch-wide
        // value could misroute a non-Claude span or skip routing for a real Claude Code span.
        boolean isClaudeCode = OpenTelemetryMappingRuleFactory.isClaudeCodeSpan(spanName);
        // agentgateway adds its routing and HTTP attributes (gateway, route, http.*, url.*) to every span; they
        // describe the proxy, not the LLM call, so the input holds only the explicitly mapped prompt attributes.
        // The scope comes from the opik.metadata.otel.scope.name attribute that the service puts on every span.
        boolean isAgentgateway = extractStringAttribute(attributes, OPIK_METADATA_PREFIX + OTEL_SCOPE_NAME_ATTR)
                .filter(OpenTelemetryMappingRuleFactory::isAgentgatewayScope)
                .isPresent();
        ObjectNode defaultBucket = isClaudeCode || isAgentgateway ? metadata : input;

        // Hold model and provider until the attribute loop completes so we can apply
        // post-processing (e.g. Elastic Inference Service routing) that needs both values.
        // Claude Code is Anthropic-only and never sends a provider attribute, so set it directly.
        String model = null;
        String provider = isClaudeCode ? "anthropic" : null;
        // Provider reported via the current `gen_ai.provider.name`, held separately so the
        // deprecated `gen_ai.system` stays authoritative. See the PROVIDER case below.
        String providerName = null;

        if (StringUtils.isNotBlank(integrationName)) {
            metadata.put("integration", integrationName);
        }

        // The operation details events carry the content when it is captured on events
        var detailsAttributes = OpenTelemetryEventsMapper.operationDetailsAttributes(events, attributes);
        var spanAndEventAttributes = detailsAttributes.isEmpty()
                ? attributes
                : Stream.concat(detailsAttributes.stream(), attributes.stream()).toList();

        // An explicit opik.metadata.<key> of the span wins over another attribute stored under the same metadata key,
        // such as rpc.method, whichever comes first. Reserved keys keep their own precedence.
        Set<String> explicitKeys = detailsAttributes.isEmpty()
                ? explicitMetadataKeys
                : Stream.concat(explicitMetadataKeys.stream(), explicitMetadataKeys(detailsAttributes).stream())
                        .collect(Collectors.toUnmodifiableSet());

        // Iterate over each attribute key-value pair
        for (KeyValue attribute : spanAndEventAttributes) {
            var key = attribute.getKey();
            var value = attribute.getValue();

            // Claude Code's `new_context` is the latest message fed to the model on llm_request
            // spans (the real LLM input); on interaction/tool spans it just repeats the prompt /
            // tool result, so it's kept in metadata there rather than input.
            if (isClaudeCode && NEW_CONTEXT_ATTR.equals(key)) {
                extractToJsonColumn(CLAUDE_CODE_LLM_SPAN.equals(spanName) ? input : metadata, key, value);
                continue;
            }

            var ruleOpt = OpenTelemetryMappingRuleFactory.findRule(key, isClaudeCode);

            if (ruleOpt.isEmpty()) {
                log.debug("No rule found for unmapped attribute key '{}'. Using default bucket.", key);
                extractToJsonColumn(defaultBucket, key, value);
                continue;
            }

            var rule = ruleOpt.get();
            Optional.ofNullable(rule.getSpanType()).ifPresent(spanBuilder::type);

            switch (rule.getOutcome()) {
                case MODEL :
                    model = value.getStringValue();
                    break;

                case PROVIDER :
                    // Two attributes carry the provider: the deprecated `gen_ai.system` and its
                    // replacement `gen_ai.provider.name`. Instrumentations mid-migration emit both,
                    // and their vocabularies differ (e.g. `xai` vs `x_ai`), so pin which one wins
                    // rather than letting OTLP attribute order decide. `gen_ai.system` stays
                    // authoritative; the newer attribute only fills in when it is absent, which
                    // keeps this strictly additive for every span that already resolves a provider.
                    if (GenAIMappingRules.PROVIDER_NAME_ATTR.equals(rule.getRule())) {
                        providerName = value.getStringValue();
                    } else {
                        provider = value.getStringValue();
                    }
                    break;

                case USAGE :
                    extractUsageField(usage, rule, key, value);
                    break;

                case COST :
                    extractCost(value).ifPresent(spanBuilder::totalEstimatedCost);
                    break;

                case INPUT :
                case OUTPUT :
                case METADATA :
                    ObjectNode node = switch (rule.getOutcome()) {
                        case INPUT -> input;
                        case OUTPUT -> output;
                        default -> metadata;
                    };

                    String jsonKey = storageKey(rule, key);
                    if (node == metadata && !key.startsWith(OPIK_METADATA_PREFIX)
                            && explicitKeys.contains(jsonKey)) {
                        break;
                    }
                    // If the suffix is empty then try merging as a JSON object,
                    // otherwise nest under the stripped key or the rule key.
                    if (jsonKey.isEmpty() && value.getValueCase() == AnyValue.ValueCase.STRING_VALUE) {
                        mergeJsonObjectOrFallback(node, rule.getRule(), key, value);
                    } else if (jsonKey.isEmpty()) {
                        extractToJsonColumn(node, rule.getRule(), value);
                    } else {
                        extractToJsonColumn(node, jsonKey, value);
                    }
                    break;

                case TAGS :
                    List<String> span_tags = extractTags(value);
                    if (CollectionUtils.isNotEmpty(span_tags)) {
                        tags.addAll(span_tags);
                    }
                    break;

                case TTFT :
                    extractTtftMillis(value).ifPresent(spanBuilder::ttft);
                    break;

                case THREAD_ID :
                    // Store as 'thread_id' in metadata for trace grouping
                    // First value wins if multiple attributes map to THREAD_ID
                    if (!metadata.has("thread_id")) {
                        extractToJsonColumn(metadata, "thread_id", value);
                    }
                    break;

                case DROP :
                    // Explicitly drop this attribute
                    break;
            }
        }

        // Process events and add them to metadata
        processEvents(events, metadata);
        processLinks(links, metadata);
        // A key the span already sets in metadata keeps its value, as a span attribute wins over the scope and
        // resource values stored under the same key.
        putIfAbsent(metadata, OTEL_TRACE_ID_METADATA_KEY, otelTraceId);
        putIfAbsent(metadata, OTEL_SPAN_ID_METADATA_KEY, otelSpanId);

        // Claude Code emits the tool result as a `tool.output` span event (Bash carries it on
        // `output`, file tools on `content`). Surface it as the tool span's output instead of
        // leaving it only in metadata.opentelemetry.events.
        if (isClaudeCode) {
            extractToolOutputEvent(events, output);
        }

        // Fall back to the current `gen_ai.provider.name` only when the deprecated `gen_ai.system`
        // did not report a provider.
        // Both sides must be non-blank: a non-string or empty `gen_ai.provider.name` yields ""
        // from getStringValue(), and assigning that would persist an empty provider where the
        // span previously carried none at all.
        if (StringUtils.isBlank(provider) && StringUtils.isNotBlank(providerName)) {
            provider = providerName;
        }

        // Normalize the reported model/provider onto Opik's canonical vocabulary — gateway
        // rewrites, semconv aliases and backend disambiguation — otherwise cost lookup and
        // provider-based filtering see a name that matches no price row. See ProviderResolvers
        // for the steps and why their order matters.
        var resolved = ProviderResolvers.resolve(model, provider, metadata);
        model = resolved.model();
        provider = resolved.provider();

        // A well-known gen_ai.operation.name wins over the type inferred from the other attributes, then an MCP
        // tools/call, which instrumentations aren't required to mark as execute_tool
        extractStringAttribute(spanAndEventAttributes, GenAIMappingRules.OPERATION_NAME_ATTR)
                .flatMap(GenAIMappingRules::spanTypeOf)
                .or(() -> extractStringAttribute(attributes, McpMappingRules.METHOD_NAME_ATTR)
                        .flatMap(McpMappingRules::spanTypeOf))
                .ifPresent(spanBuilder::type);

        // An explicit opik.span_type wins over the type inferred from the other attributes
        extractStringAttribute(attributes, GeneralMappingRules.OPIK_SPAN_TYPE_ATTR)
                .ifPresent(value -> Optional.ofNullable(SpanType.fromString(value.strip()))
                        .ifPresentOrElse(spanBuilder::type, () -> log.debug(
                                "Ignored an unknown span type, attribute '{}'",
                                GeneralMappingRules.OPIK_SPAN_TYPE_ATTR)));

        if (model != null) {
            spanBuilder.model(model);
        }
        if (provider != null) {
            spanBuilder.provider(provider);
        }

        if (!metadata.isEmpty()) {
            spanBuilder.metadata(metadata);
        }
        if (!output.isEmpty()) {
            spanBuilder.output(output);
        }
        if (!input.isEmpty()) {
            spanBuilder.input(input);
        }
        if (!usage.isEmpty()) {
            // Some integrations (e.g. PydanticAI) send prompt_tokens and completion_tokens
            // but omit total_tokens. Compute it so callers always get a complete picture.
            if (!usage.containsKey("total_tokens")
                    && usage.containsKey("prompt_tokens")
                    && usage.containsKey("completion_tokens")) {
                usage.put("total_tokens", usage.get("prompt_tokens") + usage.get("completion_tokens"));
            }
            spanBuilder.usage(usage);
        }
        if (!tags.isEmpty()) {
            spanBuilder.tags(tags);
        }
    }

    private static void putIfAbsent(ObjectNode node, String key, String value) {
        if (value != null && !node.has(key)) {
            node.put(key, value);
        }
    }

    /**
     * When the storage key is empty and the value is a string, try parsing it as a JSON object
     * and merge its fields into {@code node}, skipping {@link #RESERVED_METADATA_KEYS}. On a
     * non-object JSON value or a parse failure, fall back to storing the raw value under the
     * rule's key via {@link #extractToJsonColumn}.
     */
    private static void mergeJsonObjectOrFallback(ObjectNode node, String ruleKey, String key, AnyValue value) {
        String stringValue = value.getStringValue();

        // Only try to parse JSON-looking strings
        String trimmed = StringUtils.trimToEmpty(stringValue);
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            extractToJsonColumn(node, ruleKey, value);
            return;
        }
        try {
            var jsonNode = JsonUtils.getJsonNodeFromWholeString(stringValue);
            if (jsonNode.isObject()) {
                jsonNode.fields()
                        .forEachRemaining(entry -> {
                            if (!RESERVED_METADATA_KEYS.contains(entry.getKey())) {
                                node.set(entry.getKey(), entry.getValue());
                            }
                        });
            } else {
                extractToJsonColumn(node, ruleKey, value);
            }
        } catch (UncheckedIOException e) {
            log.warn("Failed to parse JSON, falling back to text for key '{}', error type '{}'", key,
                    e.getCause().getClass().getSimpleName());
            extractToJsonColumn(node, ruleKey, value);
        }
    }

    private static final String TOOL_OUTPUT_EVENT_NAME = "tool.output";
    private static final Set<String> TOOL_OUTPUT_CONTENT_KEYS = Set.of("output", "content");

    /**
     * Maps a Claude Code {@code tool.output} span event into the tool span's output. The event
     * carries the tool result on {@code output} (Bash) or {@code content} (file tools). The last
     * event wins if several are present.
     *
     * @param events the list of events extracted from the otel payload
     * @param output the output node to populate
     */
    private static void extractToolOutputEvent(List<Span.Event> events, ObjectNode output) {
        findLastEvent(events, Set.of(TOOL_OUTPUT_EVENT_NAME))
                .ifPresent(event -> event.getAttributesList().stream()
                        .filter(attribute -> TOOL_OUTPUT_CONTENT_KEYS.contains(attribute.getKey()))
                        .forEach(attribute -> extractToJsonColumn(output, attribute.getKey(), attribute.getValue())));
    }

    /**
     * Finds the last span event with one of the given names; the last one wins when several exist.
     */
    private static Optional<Span.Event> findLastEvent(List<Span.Event> events, Set<String> names) {
        if (CollectionUtils.isEmpty(events)) {
            return Optional.empty();
        }
        return events.stream()
                .filter(event -> names.contains(event.getName()))
                .reduce((first, second) -> second);
    }

    private static final String EXCEPTION_EVENT_NAME = "exception";
    /** The GenAI exception events, which carry the same attributes as the core {@code exception} event. */
    private static final Set<String> EXCEPTION_EVENT_NAMES = Set.of(
            EXCEPTION_EVENT_NAME,
            "gen_ai.client.inference.exception",
            "gen_ai.client.operation.exception",
            "gen_ai.client.embeddings.exception",
            "gen_ai.client.invoke_agent.exception",
            "gen_ai.execute_tool.exception",
            "gen_ai.client.fetch_response.exception",
            "gen_ai.invoke_agent.exception");
    private static final String ERROR_TYPE_ATTR = "error.type";
    private static final String EXCEPTION_TYPE_ATTR = "exception.type";
    private static final String EXCEPTION_MESSAGE_ATTR = "exception.message";
    private static final String EXCEPTION_STACKTRACE_ATTR = "exception.stacktrace";
    private static final String DEFAULT_EXCEPTION_TYPE = "Error";

    /**
     * Translates the OpenTelemetry error signals into Opik's {@link ErrorInfo}, so failed spans
     * surface as errors instead of hiding the failure inside raw event metadata. Both signals are
     * OTel core conventions emitted by every instrumentation, not PydanticAI-specific:
     * <ul>
     *     <li>An {@code exception} span event (from {@code Span.record_exception}), or one of the GenAI exception
     *     events such as {@code gen_ai.client.inference.exception}, carrying {@code exception.type} (or
     *     {@code error.type}) / {@code exception.message} / {@code exception.stacktrace}.</li>
     *     <li>A span {@code STATUS_CODE_ERROR} status with an optional message.</li>
     * </ul>
     * The exception event is richer, so it takes precedence. When several exist, the last one with a stacktrace
     * wins, else the last one.
     *
     * @param otelSpan the OpenTelemetry span to inspect
     * @return the extracted error info, or empty when the span did not fail
     */
    static Optional<ErrorInfo> extractErrorInfo(Span otelSpan) {
        // A GenAI exception event often repeats the core one without its stacktrace, so the richer event wins
        var withStacktrace = otelSpan.getEventsList().stream()
                .filter(event -> StringUtils.isNotBlank(
                        eventAttribute(event.getAttributesList(), EXCEPTION_STACKTRACE_ATTR)))
                .toList();
        var exceptionEvent = findLastEvent(withStacktrace, EXCEPTION_EVENT_NAMES)
                .or(() -> findLastEvent(otelSpan.getEventsList(), EXCEPTION_EVENT_NAMES));

        if (exceptionEvent.isPresent()) {
            var attributes = exceptionEvent.get().getAttributesList();
            var message = eventAttribute(attributes, EXCEPTION_MESSAGE_ATTR);
            return Optional.of(ErrorInfo.builder()
                    .exceptionType(StringUtils.firstNonBlank(eventAttribute(attributes, EXCEPTION_TYPE_ATTR),
                            eventAttribute(attributes, ERROR_TYPE_ATTR), DEFAULT_EXCEPTION_TYPE))
                    .message(message)
                    .traceback(StringUtils.firstNonBlank(
                            eventAttribute(attributes, EXCEPTION_STACKTRACE_ATTR), message, DEFAULT_EXCEPTION_TYPE))
                    .build());
        }

        if (otelSpan.getStatus().getCode() == Status.StatusCode.STATUS_CODE_ERROR) {
            var message = StringUtils.trimToNull(otelSpan.getStatus().getMessage());
            return Optional.of(ErrorInfo.builder()
                    .exceptionType(DEFAULT_EXCEPTION_TYPE)
                    .message(message)
                    .traceback(StringUtils.firstNonBlank(message, DEFAULT_EXCEPTION_TYPE))
                    .build());
        }

        return Optional.empty();
    }

    private static String eventAttribute(List<KeyValue> attributes, String key) {
        return attributes.stream()
                .filter(attribute -> key.equals(attribute.getKey()))
                .map(attribute -> attribute.getValue().getStringValue())
                .findFirst()
                .orElse(null);
    }

    /**
     * Uses 64-bit integer OpenTelemetry SpanId and its timestamp to prepare a good UUIDv7 id. This is actually
     * a good UUIDv7 (in opposition of the traceId) as its composed from an id and a timestamp, so spans will be
     * properly ordered in the span table.
     * The truncate timestamp option is relevant when you receive non-UUIDs in multiple batches and can't predict
     * what's going to be the actual Opik UUID from the Otel integer id you know. So we take the span timestamp truncated
     * by time window as form to make it predictable. This works fine as makes UUID predictable and they are stored next
     * to each other on Clickhouse, but it has two drawbacks: (1) traces might show up un-ordered in Traces page (a trace
     * from Monday can appear as 'newer' than a Friday trace as their UUID have the same timestamp: Sunday at 00:00:00;
     * (2) a routine running between Saturday 23:59:30 and Sunday 00:00:30 will be split in 2 traces; both incomplete.
     *
     * @param otelSpanId a OpenTelemetry 64-bit integer spanId
     * @param timestampMs a timestamp for the span in millis
     * @return a valid UUIDv7
     */
    public static UUID convertOtelIdToUUIDv7(byte[] otelSpanId, long timestampMs) {
        // Prepare the 16-byte array for the UUID
        byte[] uuidBytes = new byte[16];

        // Bytes 0-5: 48-bit timestamp (big-endian)
        long ts48 = timestampMs & 0xFFFFFFFFFFFFL; // 48 bits
        uuidBytes[0] = (byte) ((ts48 >> 40) & 0xFF);
        uuidBytes[1] = (byte) ((ts48 >> 32) & 0xFF);
        uuidBytes[2] = (byte) ((ts48 >> 24) & 0xFF);
        uuidBytes[3] = (byte) ((ts48 >> 16) & 0xFF);
        uuidBytes[4] = (byte) ((ts48 >> 8) & 0xFF);
        uuidBytes[5] = (byte) (ts48 & 0xFF);

        // Bytes 6-15: 80 bits derived from the spanId hash
        // Hash the spanId (8 bytes) using SHA-256 and take the first 10 bytes (80 bits)
        byte[] hash = DigestUtils.sha256(otelSpanId);
        System.arraycopy(hash, 0, uuidBytes, 6, 10);

        // Set the version to 7 (stored in the high nibble of byte 6)
        uuidBytes[6] = (byte) ((uuidBytes[6] & 0x0F) | 0x70);
        // Set the variant (the two most-significant bits of byte 8 should be 10)
        uuidBytes[8] = (byte) ((uuidBytes[8] & 0x3F) | 0x80);

        // Build the UUID from the byte array
        ByteBuffer byteBuffer = ByteBuffer.wrap(uuidBytes);
        long mostSigBits = byteBuffer.getLong(); // FYI: it reads and change offset
        long leastSigBits = byteBuffer.getLong();
        return new UUID(mostSigBits, leastSigBits);
    }

    /**
     * Extracts the Unix epoch timestamp in milliseconds from a UUIDv7.
     *
     * @param uuid the UUIDv7 instance
     * @return the extracted timestamp as a long (milliseconds since Unix epoch)
     */
    private long extractTimestampFromUUIDv7(UUID uuid) {
        return RetentionUtils.extractInstant(uuid).toEpochMilli();
    }

    public static Optional<String> extractOpikProjectName(List<KeyValue> attributes) {
        return extractStringAttribute(attributes, GeneralMappingRules.OPIK_PROJECT_NAME_ATTR);
    }

    /**
     * The environment values set on a span, in precedence order: {@code opik.environment}, then the semantic
     * convention {@code deployment.environment.name} and its deprecated {@code deployment.environment}. For each
     * key, the span attribute comes before the resource attribute.
     */
    public static List<String> extractEnvironments(List<KeyValue> spanAttributes, List<KeyValue> resourceAttributes) {
        return ENVIRONMENT_ATTRS.stream()
                .flatMap(key -> Stream.of(spanAttributes, resourceAttributes)
                        .flatMap(attributes -> extractStringAttribute(attributes, key).stream()))
                .map(String::strip)
                .toList();
    }

    /**
     * The resource attributes and the instrumentation scope as {@code opik.metadata.*} attributes, so that
     * {@link #toOpikSpan} stores them in the span metadata under their own keys, e.g. {@code service.name}, and
     * the scope as {@code otel.scope.name} and {@code otel.scope.version}. Only namespaced attributes, as the
     * OpenTelemetry resource conventions name them (e.g. {@code k8s.pod.name}), are copied: {@code opik.*}
     * attributes are instructions to Opik, not data, and plain or reserved keys (see
     * {@link #RESOURCE_SKIPPED_METADATA_KEYS}) would change how a span is processed.
     */
    public static List<KeyValue> toMetadataAttributes(@NonNull List<KeyValue> resourceAttributes,
            @NonNull InstrumentationScope scope) {
        var resource = resourceAttributes.stream()
                .filter(attribute -> isCopiedResourceAttribute(attribute.getKey()))
                .map(attribute -> attribute.toBuilder()
                        .setKey(OPIK_METADATA_PREFIX + attribute.getKey())
                        .build());
        var scopeAttributes = Stream.of(
                Map.entry(OTEL_SCOPE_NAME_ATTR, scope.getName()),
                Map.entry(OTEL_SCOPE_VERSION_ATTR, scope.getVersion()))
                .filter(entry -> StringUtils.isNotBlank(entry.getValue()))
                .map(entry -> KeyValue.newBuilder()
                        .setKey(OPIK_METADATA_PREFIX + entry.getKey())
                        .setValue(AnyValue.newBuilder().setStringValue(entry.getValue()))
                        .build());
        return Stream.concat(resource, scopeAttributes).toList();
    }

    /**
     * The metadata keys the attributes set explicitly with {@code opik.metadata.<key>}, other than the reserved ones.
     * Read from the received span, as the resource attributes copied before it carry the same prefix.
     */
    public static Set<String> explicitMetadataKeys(@NonNull List<KeyValue> attributes) {
        return attributes.stream()
                .map(KeyValue::getKey)
                .filter(key -> key.startsWith(OPIK_METADATA_PREFIX))
                .map(key -> key.substring(OPIK_METADATA_PREFIX.length()))
                .filter(key -> !key.isEmpty() && !RESERVED_METADATA_KEYS.contains(key))
                .collect(Collectors.toUnmodifiableSet());
    }

    private static boolean isCopiedResourceAttribute(String key) {
        return key.contains(".") && !key.startsWith(OPIK_PREFIX) && !RESOURCE_SKIPPED_METADATA_KEYS.contains(key);
    }

    /**
     * Returns the span with the given attributes placed before its own, so that a span attribute that writes the
     * same metadata key comes later and wins.
     */
    public static Span withLeadingAttributes(@NonNull Span otelSpan, @NonNull List<KeyValue> attributes) {
        if (attributes.isEmpty()) {
            return otelSpan;
        }
        return otelSpan.toBuilder()
                .clearAttributes()
                .addAllAttributes(attributes)
                .addAllAttributes(otelSpan.getAttributesList())
                .build();
    }

    /**
     * Returns the span with {@code opik.environment} set to the given environment, so that {@link #toOpikSpan}
     * reads it. The span is copied only when its own {@code opik.environment} differs, e.g. when the environment
     * comes from the resource or from {@code deployment.environment.name}.
     */
    public static Span withEnvironment(Span otelSpan, String environment) {
        if (extractOpikEnvironment(otelSpan).filter(environment::equals).isPresent()) {
            return otelSpan;
        }
        var attributes = otelSpan.getAttributesList().stream()
                .filter(attribute -> !GeneralMappingRules.OPIK_ENVIRONMENT_ATTR.equals(attribute.getKey()))
                .toList();
        return otelSpan.toBuilder()
                .clearAttributes()
                .addAllAttributes(attributes)
                .addAttributes(KeyValue.newBuilder()
                        .setKey(GeneralMappingRules.OPIK_ENVIRONMENT_ATTR)
                        .setValue(AnyValue.newBuilder().setStringValue(environment)))
                .build();
    }

    private static Optional<String> extractOpikEnvironment(Span otelSpan) {
        return extractStringAttribute(otelSpan, GeneralMappingRules.OPIK_ENVIRONMENT_ATTR)
                .map(String::strip)
                .filter(OpenTelemetryMapper::isValidEnvironment);
    }

    public static boolean isValidEnvironment(String environment) {
        return environment.length() <= ENVIRONMENT_MAX_LENGTH;
    }

    public static boolean isValidProjectName(String projectName) {
        var stripped = projectName.strip();
        return stripped.codePointCount(0, stripped.length()) <= Project.NAME_MAX_LENGTH;
    }

    /** The API limit on the length of a thread tag. */
    public static final int THREAD_TAG_MAX_LENGTH = 100;

    /**
     * The thread tags the span sets with {@code opik.thread_tags}: a JSON array string, an OTel string array or a
     * comma-separated string, parsed like {@code opik.tags}. Blank tags and tags longer than the API limit are
     * skipped, and at most {@link TagOperations#OVER_LIMIT_TAG_COUNT} are kept. Empty when the span sets none.
     */
    public static Set<String> extractThreadTags(@NonNull Span otelSpan) {
        var threadTags = new LinkedHashSet<String>();
        for (var attribute : otelSpan.getAttributesList()) {
            if (GeneralMappingRules.OPIK_THREAD_TAGS_ATTR.equals(attribute.getKey())) {
                TagOperations.addTagsUpToOverLimit(threadTags, extractTags(attribute.getValue()).stream()
                        .filter(tag -> tag.length() <= THREAD_TAG_MAX_LENGTH)
                        .toList());
            }
        }
        return threadTags;
    }

    private static Optional<String> extractStringAttribute(Span otelSpan, String key) {
        return extractStringAttribute(otelSpan.getAttributesList(), key);
    }

    /**
     * The first non-blank string value of the attribute. A plain loop: it runs several times for every ingested span,
     * where a stream pipeline per call was the largest allocation of OTel ingestion.
     */
    private static Optional<String> extractStringAttribute(List<KeyValue> attributes, String key) {
        for (var attribute : attributes) {
            if (key.equals(attribute.getKey())) {
                var value = attribute.getValue().getStringValue();
                if (StringUtils.isNotBlank(value)) {
                    return Optional.of(value);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * The span's {@code opik.trace_id}, {@code opik.span_id} and {@code opik.parent_span_id}, read in one pass over its
     * attributes; for each, the first non-blank value counts. {@link OpikIdAttributes#NONE} when it sets none of them.
     * Opik ignores a value that is not a UUIDv7 and flags it, so the caller reports it once for the whole batch.
     */
    public static OpikIdAttributes extractOpikIdAttributes(@NonNull Span otelSpan) {
        String traceId = null;
        String spanId = null;
        String parentSpanId = null;
        for (var attribute : otelSpan.getAttributesList()) {
            var key = attribute.getKey();
            if (!key.startsWith(OPIK_PREFIX)) {
                continue;
            }
            var value = attribute.getValue().getStringValue();
            if (StringUtils.isBlank(value)) {
                continue;
            }
            if (traceId == null && GeneralMappingRules.OPIK_TRACE_ID_ATTR.equals(key)) {
                traceId = value;
            } else if (spanId == null && GeneralMappingRules.OPIK_SPAN_ID_ATTR.equals(key)) {
                spanId = value;
            } else if (parentSpanId == null && GeneralMappingRules.OPIK_PARENT_SPAN_ID_ATTR.equals(key)) {
                parentSpanId = value;
            }
        }
        if (traceId == null && spanId == null && parentSpanId == null) {
            return OpikIdAttributes.NONE;
        }
        var parsedTraceId = parseUUIDv7(traceId);
        var parsedSpanId = parseUUIDv7(spanId);
        var parsedParentSpanId = parseUUIDv7(parentSpanId);
        return OpikIdAttributes.builder()
                .traceId(parsedTraceId)
                .spanId(parsedSpanId)
                .parentSpanId(parsedParentSpanId)
                .invalid((traceId != null && parsedTraceId == null) || (spanId != null && parsedSpanId == null)
                        || (parentSpanId != null && parsedParentSpanId == null))
                .build();
    }

    private static UUID parseUUIDv7(String value) {
        if (value == null) {
            return null;
        }
        try {
            var uuid = UUID.fromString(value);
            return uuid.version() == 7 ? uuid : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
