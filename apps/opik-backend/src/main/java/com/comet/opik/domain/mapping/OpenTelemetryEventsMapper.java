package com.comet.opik.domain.mapping;

import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.ScoreDestination;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.ValidationUtils;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.Span;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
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

    public static final String EVALUATION_NAME_ATTR = "gen_ai.evaluation.name";
    public static final String EVALUATION_SCORE_VALUE_ATTR = "gen_ai.evaluation.score.value";
    public static final String EVALUATION_SCORE_LABEL_ATTR = "gen_ai.evaluation.score.label";
    public static final String EVALUATION_EXPLANATION_ATTR = "gen_ai.evaluation.explanation";

    private static final String INPUT_MESSAGES_ATTR = "gen_ai.input.messages";
    private static final String OUTPUT_MESSAGES_ATTR = "gen_ai.output.messages";
    private static final Set<String> MESSAGES_KEYS = Set.of(INPUT_MESSAGES_ATTR, OUTPUT_MESSAGES_ATTR);
    /** The operation details keys mapped like span attributes; the others, usage included, aren't mapped. */
    private static final Set<String> OPERATION_DETAILS_KEYS = Set.of(INPUT_MESSAGES_ATTR, OUTPUT_MESSAGES_ATTR,
            "gen_ai.system_instructions", "gen_ai.tool.definitions", "gen_ai.operation.name");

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
        // The operation details become the input and output; the other events, evaluations included, stay raw
        events.stream().filter(event -> !OPERATION_DETAILS_EVENT.equals(event.getName())).forEach(event -> {
            var eventNode = JsonUtils.createObjectNode();
            eventNode.put(EVENT_NAME_KEY, event.getName());
            eventNode.put(EVENT_TIME_UNIX_NANO_KEY, event.getTimeUnixNano());

            // Process event attributes
            if (!CollectionUtils.isEmpty(event.getAttributesList())) {
                var eventAttributes = JsonUtils.createObjectNode();
                event.getAttributesList().forEach(attribute -> OpenTelemetryMappingUtils.extractToJsonColumn(
                        eventAttributes, attribute.getKey(), attribute.getValue()));
                eventNode.set(EVENT_ATTRIBUTES_KEY, eventAttributes);
            }

            eventsArray.add(eventNode);
        });
        if (!eventsArray.isEmpty()) {
            metadata.set(METADATA_EVENTS_KEY, eventsArray);
        }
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
        var name = stringAttribute(attributes, EVALUATION_NAME_ATTR);
        var value = attributes.stream()
                .filter(attribute -> EVALUATION_SCORE_VALUE_ATTR.equals(attribute.getKey()))
                .findFirst()
                .flatMap(attribute -> toScoreValue(attribute.getValue()));
        if (StringUtils.isBlank(name) || value.isEmpty()) {
            return Optional.empty();
        }
        // A label naming the suite assertion category would route the score to the assertion results
        var label = Optional.ofNullable(stringAttribute(attributes, EVALUATION_SCORE_LABEL_ATTR))
                .filter(category -> ScoreDestination.fromCategoryName(category) == ScoreDestination.FEEDBACK_SCORES)
                .orElse(null);
        return Optional.of(FeedbackScore.builder()
                .name(name.strip())
                .value(value.get())
                .categoryName(label)
                .reason(stringAttribute(attributes, EVALUATION_EXPLANATION_ATTR))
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
        // Rounded as the Decimal(18, 9) column would otherwise truncate, the same as the online scores
        return score.map(number -> number.scale() > ValidationUtils.SCALE
                ? number.setScale(ValidationUtils.SCALE, RoundingMode.HALF_UP)
                : number)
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
