package com.comet.opik.domain;

import com.comet.opik.api.AgentInsightsJob;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.infrastructure.AgentInsightsReportConfig;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.jakarta.rs.json.JacksonJsonProvider;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.time.Instant;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.notMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNoException;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Platform Agent Insights Report Client")
class PlatformAgentInsightsReportClientTest {

    private static final String TRIGGER_PATH = "/opik/ollie/generate-agent-insights";

    private WireMockUtils.WireMockRuntime wireMock;
    private Client httpClient;
    private PlatformAgentInsightsReportClient client;

    @BeforeAll
    void setUp() {
        wireMock = WireMockUtils.startWireMock();
        // Production injects the Dropwizard-configured client; register the app mapper so the payload
        // serializes the same way here (a bare client has no JSR-310 support and fails on the period bounds).
        httpClient = ClientBuilder.newClient().register(new JacksonJsonProvider(JsonUtils.getMapper()));

        var config = new AgentInsightsReportConfig();
        config.setTriggerUrl(wireMock.runtimeInfo().getHttpBaseUrl() + TRIGGER_PATH);
        client = new PlatformAgentInsightsReportClient(httpClient, config);
    }

    @AfterAll
    void tearDown() {
        httpClient.close();
        wireMock.server().stop();
    }

    private void stubTriggerStatus(int status) {
        wireMock.server().stubFor(post(urlPathEqualTo(TRIGGER_PATH)).willReturn(aResponse().withStatus(status)));
    }

    private void stubTriggerResponse(int status, String contentType, String body) {
        wireMock.server().stubFor(post(urlPathEqualTo(TRIGGER_PATH)).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", contentType)
                .withBody(body)));
    }

    private void trigger() {
        trigger(UUID.randomUUID().toString(), null);
    }

    private void trigger(String reportId, String guidance) {
        trigger(reportId, guidance, AgentInsightsReportType.AGENT_INSIGHTS);
    }

    private void trigger(String reportId, String guidance, AgentInsightsReportType reportType) {
        client.triggerAgentInsights(AgentInsightsReportClient.Trigger.builder()
                .reportId(reportId)
                .projectId(UUID.randomUUID())
                .workspaceId("workspace-id")
                .periodStart(Instant.now().minusSeconds(86_400))
                .periodEnd(Instant.now())
                .triggerSource("manual")
                .guidance(guidance)
                .reportType(reportType)
                .build());
    }

    @Test
    @DisplayName("A 402 rejection is named out of credits, so the run is not recorded as never started")
    void triggerAgentInsights__paymentRequired__namesOutOfCredits() {
        stubTriggerStatus(402);

        assertThatExceptionOfType(AgentInsightsTriggerException.class)
                .isThrownBy(this::trigger)
                .extracting(AgentInsightsTriggerException::getReason)
                .isEqualTo(AgentInsightsJob.FailureReason.OUT_OF_CREDITS);
    }

    @Test
    @DisplayName("A 402 for Comet's free budget is named as such, so the rollout is cancelled rather than the customer blamed")
    void triggerAgentInsights__paymentRequiredForFreeBudget__namesFreePoolExhausted() {
        stubTriggerResponse(402, "application/json", JsonUtils.writeValueAsString(
                new PlatformAgentInsightsReportClient.PaymentRequiredBody("Free diagnostics budget unavailable",
                        AgentInsightsJob.FailureReason.FREE_POOL_EXHAUSTED)));

        assertThatExceptionOfType(AgentInsightsTriggerException.class)
                .isThrownBy(this::trigger)
                .extracting(AgentInsightsTriggerException::getReason)
                .isEqualTo(AgentInsightsJob.FailureReason.FREE_POOL_EXHAUSTED);
    }

    @Test
    @DisplayName("A 402 whose body cannot be read is named out of credits, the reading that surfaces to the user")
    void triggerAgentInsights__paymentRequiredWithUnreadableBody__namesOutOfCredits() {
        // Falling back the other way would silently cancel the whole rollout over a malformed response.
        stubTriggerResponse(402, "text/html", "<html>Payment required</html>");

        assertThatExceptionOfType(AgentInsightsTriggerException.class)
                .isThrownBy(this::trigger)
                .extracting(AgentInsightsTriggerException::getReason)
                .isEqualTo(AgentInsightsJob.FailureReason.OUT_OF_CREDITS);
    }

    @Test
    @DisplayName("Any other non-2xx is named as a run that did not start")
    void triggerAgentInsights__otherError__namesDidNotStart() {
        stubTriggerStatus(500);

        // Pins the reason, not just the exception type: both failures share one type now, so asserting the
        // type alone would let a server error be reported to the user as a billing problem.
        assertThatExceptionOfType(AgentInsightsTriggerException.class)
                .isThrownBy(this::trigger)
                .extracting(AgentInsightsTriggerException::getReason)
                .isEqualTo(AgentInsightsJob.FailureReason.DID_NOT_START);
    }

    @Test
    @DisplayName("An accepted trigger does not throw")
    void triggerAgentInsights__accepted__doesNotThrow() {
        stubTriggerStatus(202);

        assertThatNoException().isThrownBy(this::trigger);
    }

    @Test
    @DisplayName("The project guidance is sent as custom_prompt, the platform field reserved for it")
    void triggerAgentInsights__withGuidance__sendsItAsCustomPrompt() {
        stubTriggerStatus(202);
        var reportId = UUID.randomUUID().toString();

        trigger(reportId, "Only report billing failures");

        wireMock.server().verify(postRequestedFor(urlPathEqualTo(TRIGGER_PATH))
                .withRequestBody(matchingJsonPath("$.report_id", equalTo(reportId)))
                .withRequestBody(matchingJsonPath("$.custom_prompt", equalTo("Only report billing failures"))));
    }

    @Test
    @DisplayName("Without guidance no custom_prompt is sent")
    void triggerAgentInsights__withoutGuidance__sendsNoCustomPrompt() {
        stubTriggerStatus(202);
        var reportId = UUID.randomUUID().toString();

        trigger(reportId, null);

        wireMock.server().verify(postRequestedFor(urlPathEqualTo(TRIGGER_PATH))
                .withRequestBody(matchingJsonPath("$.report_id", equalTo(reportId)))
                .withRequestBody(notMatching(".*custom_prompt.*")));
    }

    @Test
    @DisplayName("A Diagnostics trigger is sent as agent_insights, a skill reviews one as skill_reviews")
    void triggerAgentInsights__reportType__isSentFromTheTrigger() {
        stubTriggerStatus(202);
        var diagnosticsId = UUID.randomUUID().toString();
        var skillId = UUID.randomUUID().toString();

        trigger(diagnosticsId, null, AgentInsightsReportType.AGENT_INSIGHTS);
        trigger(skillId, null, AgentInsightsReportType.SKILL_REVIEWS);

        wireMock.server().verify(postRequestedFor(urlPathEqualTo(TRIGGER_PATH))
                .withRequestBody(matchingJsonPath("$.report_id", equalTo(diagnosticsId)))
                .withRequestBody(matchingJsonPath("$.report_type", equalTo("agent_insights"))));
        wireMock.server().verify(postRequestedFor(urlPathEqualTo(TRIGGER_PATH))
                .withRequestBody(matchingJsonPath("$.report_id", equalTo(skillId)))
                .withRequestBody(matchingJsonPath("$.report_type", equalTo("skill_reviews"))));
    }

    @Test
    @DisplayName("A 402 for Comet's skill reviews budget is named as such")
    void triggerAgentInsights__paymentRequiredForSkillBudget__namesSkillReviewsBudgetExhausted() {
        stubTriggerResponse(402, "application/json", JsonUtils.writeValueAsString(
                new PlatformAgentInsightsReportClient.PaymentRequiredBody("Skill reviews budget unavailable",
                        AgentInsightsJob.FailureReason.SKILL_REVIEWS_BUDGET_EXHAUSTED)));

        assertThatExceptionOfType(AgentInsightsTriggerException.class)
                .isThrownBy(() -> trigger(UUID.randomUUID().toString(), null,
                        AgentInsightsReportType.SKILL_REVIEWS))
                .extracting(AgentInsightsTriggerException::getReason)
                .isEqualTo(AgentInsightsJob.FailureReason.SKILL_REVIEWS_BUDGET_EXHAUSTED);
    }
}
