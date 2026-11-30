package com.comet.opik.domain.evaluators;

import com.comet.opik.api.AnnotationQueue;
import com.comet.opik.api.evaluators.AutomationRule;
import com.comet.opik.api.evaluators.EvalTriggerScope;
import com.comet.opik.utils.JsonUtils;
import lombok.Builder;
import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * The {@code annotation_queue} flavour of an automation rule: the parent row in {@code automation_rules}
 * plus the queue-specific columns from {@code automation_rule_annotation_queue_routers}.
 *
 * <p>Unlike the evaluator models this one has no API twin. A queue automation is configured through its
 * queue's own endpoints rather than the automation-rules API, so the rule is a storage arrangement — it
 * buys the shared columns and the family's conventions, not a new public resource.
 */
@Slf4j
@Builder(toBuilder = true)
public record AutomationRuleAnnotationQueueRouterModel(
        UUID id,
        UUID projectId,
        String name,
        Float samplingRate,
        boolean enabled,
        EvalTriggerScope triggerScope,
        String filters,
        String conditions,
        UUID queueId,
        AnnotationQueue.AnnotationScope scope,
        Integer maxItemsInQueue,
        Instant createdAt,
        String createdBy,
        Instant lastUpdatedAt,
        String lastUpdatedBy) implements AutomationRuleModel {

    /**
     * The previous release writes NULL to the rule's filters on every save, while it keeps the router's conditions up
     * to date. A router it saved, during a rolling deploy or after a rollback, is read back with the feedback-score
     * filters 000126 builds from those conditions, so it keeps routing; its next save here stores them. Dropped with
     * the conditions column.
     */
    public AutomationRuleAnnotationQueueRouterModel {
        if (filters == null && conditions != null) {
            filters = filterGroupsOf(conditions);
        }
    }

    private static String filterGroupsOf(String conditions) {
        // Thrown here, the row would fail the whole read it belongs to, not only its own automation.
        try {
            var groups = JsonUtils.createArrayNode();
            JsonUtils.getJsonNodeFromString(conditions).path("groups").forEach(group -> {
                var filters = JsonUtils.createArrayNode();
                group.path("conditions").forEach(condition -> {
                    if (condition.hasNonNull("score_name")) {
                        filters.addObject()
                                .put("field", "feedback_scores")
                                .put("operator", condition.path("operator").asText())
                                .put("key", condition.path("score_name").asText())
                                .put("value", condition.path("value").decimalValue().stripTrailingZeros()
                                        .toPlainString());
                    }
                });
                if (!filters.isEmpty()) {
                    groups.add(filters);
                }
            });
            return groups.isEmpty() ? null : groups.toString();
        } catch (RuntimeException exception) {
            log.warn("Unreadable annotation queue router conditions", exception);
            return null;
        }
    }

    /**
     * Derived rather than stored: the interface is shaped for evaluators, which can span projects, while a
     * router reaches exactly one through its queue. Keeping it out of the components leaves every component
     * a real column, which is what lets JDBI map this row by constructor instead of by hand.
     */
    @Override
    public Set<UUID> projectIds() {
        return Set.of(projectId);
    }

    @Override
    public AutomationRule.AutomationRuleAction action() {
        return AutomationRule.AutomationRuleAction.ANNOTATION_QUEUE_ROUTER;
    }
}
