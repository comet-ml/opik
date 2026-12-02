package com.comet.opik.domain;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

@UtilityClass
class ViewWidgets {

    static final String TYPE = "view";

    record ViewRef(@NonNull UUID viewId, int version) {
    }

    static Optional<ViewRef> findRef(JsonNode config, String widgetId) {
        return views(config)
                .filter(widget -> widgetId.equals(widget.path("id").asText(null)))
                .findFirst()
                .flatMap(ViewWidgets::ref);
    }

    static List<String> validate(JsonNode config) {
        var errors = new ArrayList<String>();
        views(config).forEach(widget -> {
            var id = widget.path("id");
            if (!id.isTextual() || id.asText().isBlank()) {
                errors.add("View widget: id must be a non-empty string");
            }
            String widgetId = id.asText();
            var widgetConfig = widget.path("config");
            if (viewId(widgetConfig).isEmpty()) {
                errors.add("View widget '%s': config.view_id must be a view id".formatted(widgetId));
            }
            if (version(widgetConfig).isEmpty()) {
                errors.add("View widget '%s': config.version must be a positive integer".formatted(widgetId));
            }
        });
        return errors;
    }

    private static Optional<ViewRef> ref(JsonNode widget) {
        var widgetConfig = widget.path("config");
        return viewId(widgetConfig).flatMap(viewId -> version(widgetConfig).map(version -> new ViewRef(viewId,
                version)));
    }

    private static Optional<UUID> viewId(JsonNode widgetConfig) {
        var id = widgetConfig.path("view_id");
        if (!id.isTextual()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(id.asText()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static Optional<Integer> version(JsonNode widgetConfig) {
        var version = widgetConfig.path("version");
        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() < 1) {
            return Optional.empty();
        }
        return Optional.of(version.intValue());
    }

    private static Stream<JsonNode> views(JsonNode config) {
        return stream(config.path("sections"))
                .flatMap(section -> stream(section.path("widgets")))
                .filter(widget -> TYPE.equals(widget.path("type").asText()));
    }

    private static Stream<JsonNode> stream(JsonNode array) {
        return array.isArray() ? StreamSupport.stream(array.spliterator(), false) : Stream.empty();
    }
}
