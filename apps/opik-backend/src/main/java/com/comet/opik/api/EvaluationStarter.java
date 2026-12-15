package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.ws.rs.BadRequestException;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;
import java.util.Optional;

/** The fixed list of evaluation starters. The type of the created object follows the starter. */
@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum EvaluationStarter {
    FIND_AND_FIX("find_and_fix", "Find and fix where your agent goes wrong", "improves", DatasetType.DATASET),
    PROMPT_REGRESSION("prompt_regression", "Change your prompt or model without causing regression", "improves",
            DatasetType.TEST_SUITE),
    COMPARE_MODELS("compare_models", "Compare models on quality, cost and speed", "improves", DatasetType.DATASET),
    FOLLOWS_PROMPT("follows_prompt", "Make sure agent follows the system prompt", "follows_instructions",
            DatasetType.TEST_SUITE),
    RIGHT_TOOLS("right_tools", "Make sure agent uses the right tools and recovers if the tool fails",
            "acts_correctly", DatasetType.DATASET),
    GROUNDED("grounded", "Make sure agent doesn't make up facts that aren't in your docs", "tells_the_truth",
            DatasetType.TEST_SUITE),
    CORRECT_ANSWER("correct_answer", "Check answers against the correct answer", "tells_the_truth",
            DatasetType.DATASET),
    REMEMBERS("remembers", "Make sure agent remembers what was said earlier in the conversation",
            "handles_conversations", DatasetType.TEST_SUITE),
    NO_PERSONAL_DATA("no_personal_data", "Make sure agent doesn't reveal personal data", "is_safe",
            DatasetType.TEST_SUITE);

    @JsonValue
    private final String id;
    private final String title;
    private final String group;
    private final DatasetType type;

    @JsonCreator
    /** For stored rows: a starter removed since the row was written reads as none. */
    public static Optional<EvaluationStarter> findById(String id) {
        return Arrays.stream(values()).filter(starter -> starter.id.equals(id)).findFirst();
    }

    public static EvaluationStarter fromId(String id) {
        return Arrays.stream(values())
                .filter(starter -> starter.id.equals(id))
                .findFirst()
                .orElseThrow(() -> new BadRequestException("Unknown evaluation starter: '%s'".formatted(id)));
    }
}
