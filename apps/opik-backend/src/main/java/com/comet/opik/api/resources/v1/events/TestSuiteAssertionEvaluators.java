package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.EvaluatorItem;
import com.comet.opik.api.EvaluatorType;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import java.util.List;

/**
 * Builds the stored LLM judge evaluator of a test suite from plain assertion sentences, in the shape the SDKs and
 * the frontend write: one boolean schema entry per assertion.
 */
@UtilityClass
public class TestSuiteAssertionEvaluators {

    private static final String NAME = "llm_judge";
    private static final String CONFIG_VERSION = "1";

    public static EvaluatorItem fromAssertions(@NonNull List<String> assertions) {
        ObjectNode config = JsonUtils.createObjectNode();
        config.put("version", CONFIG_VERSION);
        config.put("name", NAME);
        ObjectNode model = config.putObject("model");
        model.putNull("name");
        model.putNull("temperature");
        model.putNull("seed");
        model.putNull("customParameters");
        var messages = config.putArray("messages");
        messages.addObject().put("role", "SYSTEM").put("content", TestSuitePromptConstants.BASE_SYSTEM_PROMPT);
        messages.addObject().put("role", "USER").put("content", TestSuitePromptConstants.USER_MESSAGE_TEMPLATE);
        config.putObject("variables").put("input", "input").put("output", "output");
        var schema = config.putArray("schema");
        assertions.forEach(assertion -> schema.addObject()
                .put("name", assertion)
                .put("type", "BOOLEAN")
                .put("description", assertion));
        return EvaluatorItem.builder()
                .name(NAME)
                .type(EvaluatorType.LLM_JUDGE)
                .config(config)
                .build();
    }
}
