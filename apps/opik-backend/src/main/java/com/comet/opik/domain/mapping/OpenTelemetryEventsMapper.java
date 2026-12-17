package com.comet.opik.domain.mapping;

import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.ScoreDestination;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.domain.mapping.otel.GenAIMappingRules;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.ValidationUtils;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.Span;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.comet.opik.utils.ValidationUtils.MAX_FEEDBACK_SCORE_VALUE;
import static com.comet.opik.utils.ValidationUtils.MIN_FEEDBACK_SCORE_VALUE;

/**
 * Mapper for processing OpenTelemetry span events and adding them to metadata.
 * Handles conversion of OpenTelemetry events into JSON format for storage in span metadata.
 */
@UtilityClass
public class OpenTelemetryEventsMapper {

    /**
     * Key used to store events array in metadata.
     */
    public static final String METADATA_EVENTS_KEY = "opentelemetry.events";

    /**
     * Key used to store event name in event node.
     */
    public static final String EVENT_NAME_KEY = "name";

    /**
     * Key used to store event timestamp in event node.
     */
    public static final String EVENT_TIME_UNIX_NANO_KEY = "time_unix_nano";

    /**
     * Key used to store event attributes in the event node.
     */
    public static final String EVENT_ATTRIBUTES_KEY = "attributes";

    /** GenAI event carrying an evaluation of the span's output; it becomes a feedback score on the span. */
    public static final String EVALUATION_RESULT_EVENT = "gen_ai.evaluation.result";

    /** GenAI event carrying the inference messages when content is captured on events. */
    public static final String OPERATION_DETAILS_EVENT = "gen_ai.client.inference.operation.details";

    private static final String INPUT_MESSAGES_ATTR = "gen_ai.input.messages";
    private static final String OUTPUT_MESSAGES_ATTR = "gen_ai.output.messages";
    private static final Set<String> MESSAGES_KEYS = Set.of(INPUT_MESSAGES_ATTR, OUTPUT_MESSAGES_ATTR);
    /** The captured content of the operation details, which becomes the input and output: not kept in the event. */
    private static final Set<String> OPERATION_DETAILS_CONTENT_KEYS = Set.of(INPUT_MESSAGES_ATTR, OUTPUT_MESSAGES_ATTR,
            "gen_ai.system_instructions", "gen_ai.tool.definitions");
    /** The operation details keys mapped like span attributes; the others, usage included, aren't mapped. */
    private static final Set<String> OPERATION_DETAILS_KEYS = Stream.concat(OPERATION_DETAILS_CONTENT_KEYS.stream(),
            Stream.of(GenAIMappingRules.OPERATION_NAME_ATTR)).collect(Collectors.toUnmodifiableSet());

    private static final BigDecimal MIN_SCORE = new BigDecimal(MIN_FEEDBACK_SCORE_VALUE);
    private static final BigDecimal MAX_SCORE = new BigDecimal(MAX_FEEDBACK_SCORE_VALUE);

    /**
     * Processes OpenTelemetry span events and adds them to the metadata object.
     *
     * @param events   the list of events extracted from the otel payload
     * @param metadata the metadata object where events will be added
     */
    public static void processEvents(List<Span.Event> events, ObjectNode metadata) {
        if (CollectionUtils.isEmpty(events)) {
            return;
        }
        Objects.requireNonNull(metadata);

        var eventsArray = JsonUtils.createArrayNode();
        // Every event stays raw, evaluations included. The operation details keep their other attributes, such as the
        // usage, finish reasons and response id and model, but not the captured content, which becomes the input and
        // output.
        events.forEach(event -> {
            var eventNode = JsonUtils.createObjectNode();
            eventNode.put(EVENT_NAME_KEY, event.getName());
            eventNode.put(EVENT_TIME_UNIX_NANO_KEY, event.getTimeUnixNano());

            var isOperationDetails = OPERATION_DETAILS_EVENT.equals(event.getName());
            var attributes = event.getAttributesList().stream()
                    .filter(attribute -> !isOperationDetails
                            || !OPERATION_DETAILS_CONTENT_KEYS.contains(attribute.getKey()))
                    .toList();
            if (!attributes.isEmpty()) {
                var eventAttributes = JsonUtils.createObjectNode();
                attributes.forEach(attribute -> OpenTelemetryMappingUtils.extractToJsonColumn(
                        eventAttributes, attribute.getKey(), attribute.getValue()));
                eventNode.set(EVENT_ATTRIBUTES_KEY, eventAttributes);
            }

            eventsArray.add(eventNode);
        });
        metadata.set(METADATA_EVENTS_KEY, eventsArray);
    }

    /**
     * The attributes of the {@code gen_ai.client.inference.operation.details} events to be mapped like span
     * attributes: only the captured content and the operation name, and only those the span doesn't carry itself, so
     * the span's own attributes win. The messages of several events are concatenated in event order, otherwise the
     * last event wins.
     */
    public static List<KeyValue> operationDetailsAttributes(List<Span.Event> events, List<KeyValue> spanAttributes) {
        if (CollectionUtils.isEmpty(events)) {
            return List.of();
        }
        var spanKeys = spanAttributes.stream().map(KeyValue::getKey).collect(Collectors.toSet());
        return events.stream()
                .filter(event -> OPERATION_DETAILS_EVENT.equals(event.getName()))
                .flatMap(event -> event.getAttributesList().stream())
                .filter(attribute -> OPERATION_DETAILS_KEYS.contains(attribute.getKey()))
                .filter(attribute -> !spanKeys.contains(attribute.getKey()))
                .collect(Collectors.groupingBy(KeyValue::getKey, LinkedHashMap::new, Collectors.toList()))
                .values().stream()
                .map(OpenTelemetryEventsMapper::mergeOperationDetails)
                .toList();
    }

    private static KeyValue mergeOperationDetails(List<KeyValue> attributes) {
        var last = attributes.getLast();
        if (attributes.size() == 1 || !MESSAGES_KEYS.contains(last.getKey())) {
            return last;
        }
        var messages = JsonUtils.createArrayNode();
        attributes.forEach(attribute -> {
            var holder = JsonUtils.createObjectNode();
            OpenTelemetryMappingUtils.extractToJsonColumn(holder, attribute.getKey(), attribute.getValue());
            var value = holder.get(attribute.getKey());
            if (value == null) {
                return;
            }
            if (value.isArray()) {
                messages.addAll((ArrayNode) value);
            } else {
                messages.add(value);
            }
        });
        return KeyValue.newBuilder()
                .setKey(last.getKey())
                .setValue(AnyValue.newBuilder().setStringValue(JsonUtils.writeValueAsString(messages)))
                .build();
    }

    /**
     * The feedback scores of a span: its own {@code gen_ai.evaluation.*} attributes, then its
     * {@code gen_ai.evaluation.result} events. One score per name, the last one wins, as a feedback score of the
     * same name replaces the previous one when stored.
     */
    /**
     * Whether a span of the request carries an evaluation, as a {@code gen_ai.evaluation.result} event or as
     * {@code gen_ai.evaluation.name} on the span. A cheap scan rather than the scores themselves: an evaluation that
     * makes no score still counts, so the answer may say yes for a request that stores no score.
     */
    public static boolean carriesEvaluations(@NonNull ExportTraceServiceRequest request) {
        return request.getResourceSpansList().stream()
                .flatMap(resourceSpans -> resourceSpans.getScopeSpansList().stream())
                .flatMap(scopeSpans -> scopeSpans.getSpansList().stream())
                .anyMatch(span -> span.getEventsList().stream()
                        .anyMatch(event -> EVALUATION_RESULT_EVENT.equals(event.getName()))
                        || span.getAttributesList().stream()
                                .anyMatch(attribute -> GenAIMappingRules.EVALUATION_NAME_ATTR
                                        .equals(attribute.getKey())));
    }

    public static List<FeedbackScore> extractFeedbackScores(@NonNull Span otelSpan) {
        var fromEvents = otelSpan.getEventsList().stream()
                .filter(event -> EVALUATION_RESULT_EVENT.equals(event.getName()))
                .map(Span.Event::getAttributesList);
        return Stream.concat(Stream.of(otelSpan.getAttributesList()), fromEvents)
                .flatMap(attributes -> toFeedbackScore(attributes).stream())
                .collect(Collectors.toMap(FeedbackScore::name, Function.identity(),
                        (first, last) -> last, LinkedHashMap::new))
                .values().stream()
                .toList();
    }

    /**
     * A feedback score from the {@code gen_ai.evaluation.*} attributes. It needs a name and a numeric value in the
     * feedback score range: a label alone isn't turned into a number, which would skew the score's averages. The
     * label is the category name, the explanation the reason.
     */
    private static Optional<FeedbackScore> toFeedbackScore(List<KeyValue> attributes) {
        var name = stringAttribute(attributes, GenAIMappingRules.EVALUATION_NAME_ATTR);
        var value = attributes.stream()
                .filter(attribute -> GenAIMappingRules.EVALUATION_SCORE_VALUE_ATTR.equals(attribute.getKey()))
                .findFirst()
                .flatMap(attribute -> toScoreValue(attribute.getValue()));
        if (StringUtils.isBlank(name) || value.isEmpty()) {
            return Optional.empty();
        }
        // A label naming the suite assertion category would route the score to the assertion results
        var label = Optional.ofNullable(stringAttribute(attributes, GenAIMappingRules.EVALUATION_SCORE_LABEL_ATTR))
                .filter(category -> ScoreDestination.fromCategoryName(category) == ScoreDestination.FEEDBACK_SCORES)
                .orElse(null);
        return Optional.of(FeedbackScore.builder()
                .name(name.strip())
                .value(value.get())
                .categoryName(label)
                .reason(stringAttribute(attributes, GenAIMappingRules.EVALUATION_EXPLANATION_ATTR))
                .source(ScoreSource.SDK)
                .build());
    }

    private static Optional<BigDecimal> toScoreValue(AnyValue value) {
        Optional<BigDecimal> score = switch (value.getValueCase()) {
            case DOUBLE_VALUE -> Double.isFinite(value.getDoubleValue())
                    ? Optional.of(BigDecimal.valueOf(value.getDoubleValue()))
                    : Optional.empty();
            case INT_VALUE -> Optional.of(BigDecimal.valueOf(value.getIntValue()));
            case STRING_VALUE, BOOL_VALUE, ARRAY_VALUE, KVLIST_VALUE, BYTES_VALUE, STRING_VALUE_STRINDEX,
                    VALUE_NOT_SET ->
                Optional.empty();
        };
        return score.map(ValidationUtils::toStorableScale)
                .filter(number -> number.compareTo(MIN_SCORE) >= 0 && number.compareTo(MAX_SCORE) <= 0);
    }

    private static String stringAttribute(List<KeyValue> attributes, String key) {
        return attributes.stream()
                .filter(attribute -> key.equals(attribute.getKey()))
                .map(attribute -> StringUtils.trimToNull(attribute.getValue().getStringValue()))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }
}
