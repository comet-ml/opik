package com.comet.opik.domain;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.LongHistogram;
import io.opentelemetry.api.metrics.Meter;
import lombok.experimental.UtilityClass;

/**
 * Shared OpenTelemetry instruments and attribute keys for the Agent Insights pipeline (OPIK-7052).
 * The instruments are built once here from a single meter so every path emits under the same
 * instrumentation scope; the enqueue/error counters in particular are shared by the daily sweep
 * ({@code AgentInsightsReportJob}) and the manual {@code /trigger} ({@code AgentInsightsJobService}).
 */
@UtilityClass
public class AgentInsightsMetrics {

    public static final String METER_NAME = "opik.agent_insights";

    private static final Meter METER = GlobalOpenTelemetry.get().getMeter(METER_NAME);

    public static final LongHistogram SWEEP_DURATION_MS = METER
            .histogramBuilder("sweep_duration_ms")
            .setDescription("Wall time of the daily Agent Insights sweep; _count by outcome gives run totals")
            .setUnit("ms")
            .ofLongs()
            .build();

    public static final LongHistogram SKILL_REVIEWS_SWEEP_DURATION_MS = METER
            .histogramBuilder("skill_reviews_sweep_duration_ms")
            .setDescription("Wall time of the nightly skill reviews sweep; _count by outcome gives run totals")
            .setUnit("ms")
            .ofLongs()
            .build();

    public static final LongHistogram AUTO_FIRST_RUN_DURATION_MS = METER
            .histogramBuilder("auto_first_run_duration_ms")
            .setDescription("Wall time of the auto-first-run sweep; _count by outcome gives run totals")
            .setUnit("ms")
            .ofLongs()
            .build();

    public static final LongCounter REPORTS_ENQUEUED = METER
            .counterBuilder("reports_enqueued_total")
            .setDescription("Report run enqueue attempts onto the trigger queue, by trigger source and outcome")
            .build();

    public static final LongCounter REPORTS_TRIGGERED = METER
            .counterBuilder("reports_triggered_total")
            .setDescription("Report trigger calls to the platform, by outcome")
            .build();

    public static final LongCounter REPORTS_RECEIVED = METER
            .counterBuilder("reports_received_total")
            .setDescription("Generated reports received on the reporting endpoint")
            .build();

    public static final LongCounter ISSUES_REPORTED = METER
            .counterBuilder("issues_reported_total")
            .setDescription("Issues persisted from generated reports")
            .build();

    public static final AttributeKey<String> TRIGGER = AttributeKey.stringKey("trigger");
    public static final AttributeKey<String> REPORT_TYPE = AttributeKey.stringKey("report_type");
    public static final AttributeKey<String> OUTCOME = AttributeKey.stringKey("outcome");

    public static final String SCHEDULED = "scheduled";
    public static final String MANUAL = "manual";
    public static final String AUTO_FIRST_RUN = "auto_first_run";
    public static final String SUCCESS = "success";
    public static final String FAILURE = "failure";

    // Cached attribute sets for the fixed label combinations emitted on hot paths (sweep/trigger/enqueue),
    // so the counters/histogram reuse one immutable Attributes instance per outcome instead of allocating.
    public static final Attributes TRIGGERED_AGENT_INSIGHTS_SUCCESS = Attributes.of(OUTCOME, SUCCESS, REPORT_TYPE,
            "agent_insights");
    public static final Attributes TRIGGERED_AGENT_INSIGHTS_FAILURE = Attributes.of(OUTCOME, FAILURE, REPORT_TYPE,
            "agent_insights");
    public static final Attributes TRIGGERED_SKILL_REVIEWS_SUCCESS = Attributes.of(OUTCOME, SUCCESS, REPORT_TYPE,
            "skill_reviews");
    public static final Attributes TRIGGERED_SKILL_REVIEWS_FAILURE = Attributes.of(OUTCOME, FAILURE, REPORT_TYPE,
            "skill_reviews");
    public static final Attributes OUTCOME_SUCCESS = Attributes.of(OUTCOME, SUCCESS);
    public static final Attributes OUTCOME_FAILURE = Attributes.of(OUTCOME, FAILURE);
    public static final Attributes ENQUEUE_SCHEDULED_SUCCESS = Attributes.of(TRIGGER, SCHEDULED, OUTCOME, SUCCESS);
    public static final Attributes ENQUEUE_SCHEDULED_FAILURE = Attributes.of(TRIGGER, SCHEDULED, OUTCOME, FAILURE);
    public static final Attributes ENQUEUE_MANUAL_SUCCESS = Attributes.of(TRIGGER, MANUAL, OUTCOME, SUCCESS);
    public static final Attributes ENQUEUE_MANUAL_FAILURE = Attributes.of(TRIGGER, MANUAL, OUTCOME, FAILURE);
    public static final Attributes ENQUEUE_AUTO_FIRST_RUN_SUCCESS = Attributes.of(TRIGGER, AUTO_FIRST_RUN, OUTCOME,
            SUCCESS);
    public static final Attributes ENQUEUE_AUTO_FIRST_RUN_FAILURE = Attributes.of(TRIGGER, AUTO_FIRST_RUN, OUTCOME,
            FAILURE);
}
