package com.comet.opik.domain.mapping.otel;

import com.comet.opik.domain.SpanType;
import com.comet.opik.domain.mapping.OpenTelemetryMappingRule;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Mapping rules for GenAI integration.
 */
@UtilityClass
public final class GenAIMappingRules {

    public static final String SOURCE = "GenAI";

    /** Current semantic-convention provider attribute; replaced the deprecated {@code gen_ai.system}. */
    public static final String PROVIDER_NAME_ATTR = "gen_ai.provider.name";
    public static final String OPERATION_NAME_ATTR = "gen_ai.operation.name";

    /** The attributes of a {@code gen_ai.evaluation.result} event, which becomes a feedback score. */
    public static final String EVALUATION_NAME_ATTR = "gen_ai.evaluation.name";
    public static final String EVALUATION_SCORE_VALUE_ATTR = "gen_ai.evaluation.score.value";
    public static final String EVALUATION_SCORE_LABEL_ATTR = "gen_ai.evaluation.score.label";
    public static final String EVALUATION_EXPLANATION_ATTR = "gen_ai.evaluation.explanation";

    public static final String TIME_TO_FIRST_CHUNK_ATTR = "gen_ai.response.time_to_first_chunk";

    // The well-known gen_ai.operation.name values. Agent, workflow, retrieval and memory operations aren't model calls,
    // even when they carry attributes that would type them llm (e.g. gen_ai.system_instructions on invoke_agent).
    // fetch_response reads back a stored response without running inference.
    private static final Map<String, SpanType> SPAN_TYPE_BY_OPERATION = Map.ofEntries(
            Map.entry("chat", SpanType.llm),
            Map.entry("text_completion", SpanType.llm),
            Map.entry("generate_content", SpanType.llm),
            Map.entry("embeddings", SpanType.llm),
            Map.entry("realtime_inference", SpanType.llm),
            Map.entry("execute_tool", SpanType.tool),
            Map.entry("invoke_agent", SpanType.general),
            Map.entry("create_agent", SpanType.general),
            Map.entry("invoke_workflow", SpanType.general),
            Map.entry("invoke_runner", SpanType.general),
            Map.entry("plan", SpanType.general),
            Map.entry("retrieval", SpanType.general),
            Map.entry("fetch_response", SpanType.general),
            Map.entry("user_speech", SpanType.general),
            Map.entry("search_memory", SpanType.general),
            Map.entry("create_memory", SpanType.general),
            Map.entry("update_memory", SpanType.general),
            Map.entry("upsert_memory", SpanType.general),
            Map.entry("delete_memory", SpanType.general),
            Map.entry("create_memory_store", SpanType.general),
            Map.entry("delete_memory_store", SpanType.general));

    private static final List<OpenTelemetryMappingRule> RULES = List.of(
            // Exact keys: the legacy indexed gen_ai.prompt.<n>.* attributes keep falling to the input.
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.prompt").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.INPUT).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.prompt.variables").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.INPUT)
                    .build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.prompt.name").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.METADATA)
                    .build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.prompt.version").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.METADATA)
                    .build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.completion").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.OUTPUT)
                    .build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.request_model").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.MODEL)
                    .spanType(SpanType.llm).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.response_model").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.MODEL)
                    .spanType(SpanType.llm).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.request.model").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.MODEL)
                    .spanType(SpanType.llm).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.response.id").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.METADATA)
                    .spanType(SpanType.llm).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.response.model").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.MODEL)
                    .spanType(SpanType.llm).build(),
            OpenTelemetryMappingRule.builder()
                    .rule(TIME_TO_FIRST_CHUNK_ATTR).source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.TTFT)
                    .build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.system").source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.PROVIDER)
                    .spanType(SpanType.llm).build(),
            // Replacement for the deprecated `gen_ai.system`. Instrumentations migrating to the
            // current semconv emit this one (and often both). OpenTelemetryMapper keeps
            // `gen_ai.system` authoritative when present; see PROVIDER_NAME_ATTR there.
            //
            // Deliberately carries no spanType, unlike `gen_ai.system`: the current semconv defines
            // this attribute on `execute_tool` and `invoke_agent` spans as well as inference spans.
            // enrichSpanWithAttributes applies spanType unconditionally as it walks the attributes,
            // so claiming `llm` here would retype a fully-migrated `execute_tool` span (one emitting
            // no `gen_ai.system`) as an LLM call. Inference spans still type themselves `llm` via
            // their model/usage attributes.
            OpenTelemetryMappingRule.builder()
                    .rule(PROVIDER_NAME_ATTR).source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.PROVIDER)
                    .build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.usage.cost").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.COST).spanType(SpanType.llm).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.usage.cost.amount").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.COST).spanType(SpanType.llm).build(),
            // String `gen_ai.usage.cost.*` attributes must match before the `gen_ai.usage.` prefix, which rejects the request on non-numeric strings.
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.usage.cost.currency").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).spanType(SpanType.llm).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.usage.cost.source").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).spanType(SpanType.llm).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.usage.").isPrefix(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.USAGE).spanType(SpanType.llm).build(),
            // URIs of content stored elsewhere and the requested output type, not content: before the input/output
            // prefixes.
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.input.messages_ref").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.output.messages_ref").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.output.type").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.input.").isPrefix(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.INPUT).spanType(SpanType.llm).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.output.").isPrefix(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.OUTPUT).spanType(SpanType.llm).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.system_instructions").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.INPUT).spanType(SpanType.llm).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.system_instructions_ref").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.cost.").isPrefix(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).spanType(SpanType.llm).build(),
            // Tool call arguments/result carry the tool span's input/output. They must be
            // matched before the broad `gen_ai.tool.` prefix below, otherwise that prefix
            // would bucket them into METADATA and the tool span would lose input/output.
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.tool.call.arguments").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.INPUT)
                    .spanType(SpanType.tool).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.tool.call.result").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.OUTPUT)
                    .spanType(SpanType.tool).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.tool.definitions_ref").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.tool.").isPrefix(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.agent.").isPrefix(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            // The query and the results of a retrieval or memory operation, before their metadata prefixes.
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.retrieval.query.text").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.INPUT).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.retrieval.documents").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.OUTPUT).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.memory.query.text").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.INPUT).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.memory.records").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.OUTPUT).build(),
            // Settings and identifiers, not content. Full keys: their suffixes overlap (e.g. service_tier on the
            // request and the response, id on the agent and the main agent).
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.retrieval.").isPrefix(true).keepKey(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.memory.").isPrefix(true).keepKey(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.main_agent.").isPrefix(true).keepKey(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.transfer.").isPrefix(true).keepKey(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.skill.").isPrefix(true).keepKey(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.token.").isPrefix(true).keepKey(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.framework").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.request.").isPrefix(true).keepKey(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.response").isPrefix(true).keepKey(true).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule(OPERATION_NAME_ATTR).source(SOURCE).outcome(OpenTelemetryMappingRule.Outcome.METADATA)
                    .build(),
            // The evaluation attributes also make a feedback score, see OpenTelemetryEventsMapper
            OpenTelemetryMappingRule.builder()
                    .rule(EVALUATION_NAME_ATTR).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule(EVALUATION_SCORE_VALUE_ATTR).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule(EVALUATION_SCORE_LABEL_ATTR).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule(EVALUATION_EXPLANATION_ATTR).source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.conversation.id").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.THREAD_ID).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.conversation.compacted").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.realtime_session.id").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.data_source.id").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("gen_ai.embeddings.dimension.count").source(SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build());

    public static List<OpenTelemetryMappingRule> getRules() {
        return RULES;
    }

    /**
     * The span type a well-known {@code gen_ai.operation.name} value implies, or empty for a custom one. Matched
     * ignoring case, like {@code opik.span_type}.
     */
    public static Optional<SpanType> spanTypeOf(@NonNull String operationName) {
        return Optional.ofNullable(SPAN_TYPE_BY_OPERATION.get(operationName.strip().toLowerCase(Locale.ROOT)));
    }
}
