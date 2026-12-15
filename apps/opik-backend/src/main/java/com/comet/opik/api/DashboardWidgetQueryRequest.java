package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Builder;

import java.time.Instant;

import static com.comet.opik.api.view.ViewVersion.INPUT_NAME_PATTERN;
import static com.comet.opik.api.view.ViewVersion.MAX_INPUT_NAME_LENGTH;

/**
 * The dashboard date range a saved widget query runs over. The query itself is read from the saved widget; the
 * caller never sends SQL.
 */
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record DashboardWidgetQueryRequest(
        @Nullable @Schema(description = "Start of the date range, bound to {{window_start}} in the dashboard saved query. Omit for all time.") Instant intervalStart,
        @Nullable @Schema(description = "End of the date range, bound to {{window_end}} in the dashboard saved query. Omit for now.") Instant intervalEnd,
        @Nullable @Pattern(regexp = INPUT_NAME_PATTERN) @Size(max = MAX_INPUT_NAME_LENGTH) @Schema(description = "For a view widget: the name of the view input whose saved query to run.") String input,
        @Nullable @Positive @Schema(description = "For a view widget: the version of the widget's view to read the input from. Omit for the version the saved widget pins.") Integer version) {
}
