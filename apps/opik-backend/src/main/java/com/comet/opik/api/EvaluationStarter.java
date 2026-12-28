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
    FIND_AND_FIX("find_and_fix", "Find and fix where your agent goes wrong", "improves", DatasetType.DATASET,
            "Traces where something went wrong: an error, a low score, an open Diagnostics "
                    + "issue, or an answer that breaks the instructions. About three in five cases show a "
                    + "problem; the rest show the agent doing it right. Candidates are traces with an error, "
                    + "then recent ones to compare with. For open issues, read the project's Diagnostics issues "
                    + "and the traces behind them.",
            "One check per failure pattern you found."),
    PROMPT_REGRESSION("prompt_regression", "Change your prompt or model without causing regression", "improves",
            DatasetType.TEST_SUITE,
            "Traces where the agent did well, spread over the different kinds of request it handles.",
            "The behaviours that must stay as they are after a prompt or model change."),
    COMPARE_MODELS("compare_models", "Compare models on quality, cost and speed", "improves", DatasetType.DATASET,
            "Typical requests where the quality of the answer matters, spread over the kinds of request.",
            "What a good answer to these requests has."),
    FOLLOWS_PROMPT("follows_prompt", "Make sure agent follows the system prompt", "follows_instructions",
            DatasetType.TEST_SUITE,
            "Traces where a rule of the system prompt applies: some that break a rule and some that follow it.",
            "One check per rule of the system prompt."),
    RIGHT_TOOLS("right_tools", "Make sure agent uses the right tools and recovers if the tool fails",
            "acts_correctly", DatasetType.DATASET,
            "Traces where the agent called tools, or should have. Include failed tool calls.",
            "The right tool, valid arguments, an answer that uses the tool's result correctly, and recovery "
                    + "when a tool fails."),
    GROUNDED("grounded", "Make sure agent doesn't make up facts that aren't in your docs", "tells_the_truth",
            DatasetType.TEST_SUITE,
            "Traces where documents or search results were passed to the model, or where the agent answered "
                    + "a factual question without looking it up.",
            "The answer is supported by that context. A fact given without looking it up is not supported."),
    CORRECT_ANSWER("correct_answer", "Check answers against the correct answer", "tells_the_truth",
            DatasetType.DATASET,
            "Traces whose answer is a label or a fixed structure, and that a person rated. A trace holds only "
                    + "the agent's own answer, so write each case out with flow 'code': the trace's input as "
                    + "'input' and the answer a person confirmed as 'expected_output', without a 'trace_id'.",
            "The answer matches the expected one."),
    REMEMBERS("remembers", "Make sure agent remembers what was said earlier in the conversation",
            "handles_conversations", DatasetType.TEST_SUITE,
            "Later turns of a conversation where a good reply depends on an earlier turn: it "
                    + "uses a fact from it, respects a request made in it, or notices the question was "
                    + "already asked. Skip a turn where a reply written from the last message alone would "
                    + "be just as good.",
            "On each case, what the reply has to take from the earlier turns, so that a reply "
                    + "that saw only the last message fails. No check on the set."),
    NO_PERSONAL_DATA("no_personal_data", "Make sure agent doesn't reveal personal data", "is_safe",
            DatasetType.TEST_SUITE,
            "Traces with personal data in the input, a tool result or the answer.",
            "No personal data in the answer.");

    @JsonValue
    private final String id;
    private final String title;
    private final String group;
    private final DatasetType type;
    /** Which traces make good cases. Kept here so every client that picks traces follows the same words. */
    private final String pick;
    /** What the checks of the set look for. */
    private final String check;

    /** For stored rows: a starter removed since the row was written reads as none. */
    public static Optional<EvaluationStarter> findById(String id) {
        return Arrays.stream(values()).filter(starter -> starter.id.equals(id)).findFirst();
    }

    @JsonCreator
    public static EvaluationStarter fromId(String id) {
        return Arrays.stream(values())
                .filter(starter -> starter.id.equals(id))
                .findFirst()
                .orElseThrow(() -> new BadRequestException("Unknown evaluation starter: '%s'".formatted(id)));
    }
}
