package com.comet.opik.domain;

import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ViewWidgetsTest {

    private static final String WIDGET_ID = UUID.randomUUID().toString();
    private static final UUID VIEW_ID = UUID.randomUUID();

    @Test
    @DisplayName("finds the view and pinned version a view widget references by widget id")
    void findRef__whenViewWidget__thenReturnsIt() {
        var config = config("view", "\"view_id\": \"%s\", \"version\": 3".formatted(VIEW_ID));
        var expected = new ViewWidgets.ViewRef(VIEW_ID, 3);

        assertThat(ViewWidgets.findRef(config, WIDGET_ID)).contains(expected);
        assertThat(ViewWidgets.validate(config)).isEmpty();
    }

    @Test
    @DisplayName("finds nothing for another widget type, an unknown widget, or a malformed view id or version")
    void findRef__whenNotAValidViewWidget__thenEmpty() {
        var valid = "\"view_id\": \"%s\", \"version\": 1".formatted(VIEW_ID);

        assertThat(ViewWidgets.findRef(config("ollie_chart", valid), WIDGET_ID)).isEmpty();
        assertThat(ViewWidgets.findRef(config("view", valid), "other")).isEmpty();
        assertThat(ViewWidgets.findRef(config("view", "\"view_id\": \"not-a-uuid\", \"version\": 1"), WIDGET_ID))
                .isEmpty();
        assertThat(ViewWidgets.findRef(config("view", "\"view_id\": \"%s\"".formatted(VIEW_ID)), WIDGET_ID))
                .isEmpty();
        assertThat(ViewWidgets.findRef(config("view", "\"view_id\": \"%s\", \"version\": 0".formatted(VIEW_ID)),
                WIDGET_ID)).isEmpty();
    }

    @Test
    @DisplayName("requires a view id and a positive integer version on every view widget")
    void validate__whenViewIdOrVersionInvalid__thenErrors() {
        var viewIdError = "View widget '%s': config.view_id must be a view id".formatted(WIDGET_ID);
        var versionError = "View widget '%s': config.version must be a positive integer".formatted(WIDGET_ID);

        assertThat(ViewWidgets.validate(config("view", ""))).containsExactly(viewIdError, versionError);
        assertThat(ViewWidgets.validate(config("view", "\"view_id\": 1, \"version\": 1")))
                .containsExactly(viewIdError);
        for (String version : new String[]{"0", "-1", "1.5", "\"1\"", "null", "4294967296"}) {
            assertThat(ViewWidgets.validate(
                    config("view", "\"view_id\": \"%s\", \"version\": %s".formatted(VIEW_ID, version))))
                    .as("version %s", version)
                    .containsExactly(versionError);
        }
        assertThat(ViewWidgets.validate(config("text_markdown", ""))).isEmpty();
    }

    @Test
    @DisplayName("requires an id on every view widget")
    void validate__whenWidgetIdMissingOrBlank__thenError() {
        var widgetConfig = "\"view_id\": \"%s\", \"version\": 1".formatted(VIEW_ID);
        for (String id : new String[]{null, "\"\"", "\"  \"", "1"}) {
            var config = JsonUtils.getJsonNodeFromString("""
                    {"sections": [{"id": "s1", "widgets": [
                        {%s"type": "view", "config": {%s}}
                    ]}]}
                    """.formatted(id == null ? "" : "\"id\": %s, ".formatted(id), widgetConfig));

            assertThat(ViewWidgets.validate(config)).as("id %s", id)
                    .containsExactly("View widget: id must be a non-empty string");
        }
    }

    private static JsonNode config(String type, String widgetConfig) {
        return JsonUtils.getJsonNodeFromString("""
                {"sections": [{"id": "s1", "widgets": [
                    {"id": "%s", "type": "%s", "config": {%s}}
                ]}]}
                """.formatted(WIDGET_ID, type, widgetConfig));
    }
}
