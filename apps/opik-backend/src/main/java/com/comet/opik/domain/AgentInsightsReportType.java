package com.comet.opik.domain;

import com.comet.opik.infrastructure.db.HasValue;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** What a run on the Agent Insights queue does. The value is the platform's {@code report_type}. */
@Getter
@RequiredArgsConstructor
public enum AgentInsightsReportType implements HasValue {
    AGENT_INSIGHTS("agent_insights"),
    SKILL_REVIEWS("skill_reviews");

    @JsonValue
    private final String value;
}
