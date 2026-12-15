package com.comet.opik.domain.llm.structuredoutput;

import com.comet.opik.api.LlmProvider;
import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchema;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import jakarta.ws.rs.BadRequestException;
import lombok.AccessLevel;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public class InstructionStrategy implements StructuredOutputStrategy {

    private static final ObjectMapper OBJECT_MAPPER = JsonUtils.getMapper();
    private static final String INSTRUCTION = """
            IMPORTANT:
            You must respond with ONLY a single valid JSON object that conforms to the structure of the example below.
            Pay attention to the field names and data types (boolean, integer, double).
            Do NOT include any other text, explanation, or markdown formatting.
            The JSON object should look like this:
            %s

            Here are the descriptions for each field:
            %s""";

    private final boolean alwaysInSystemMessage;

    public static InstructionStrategy forProvider(@NonNull LlmProvider provider) {
        // Custom, Bedrock and Ollama provider keys all resolve to CUSTOM_LLM (their models are named custom-llm/...),
        // and that is where users put a gateway in front of the judge model. Gateways that screen user messages for
        // prompt injection, such as Bedrock Guardrails' prompt attack filter, block this instruction in a user
        // message. Other providers keep it in the user message of a rule without a system message, so what existing
        // rules send doesn't change.
        return new InstructionStrategy(provider == LlmProvider.CUSTOM_LLM);
    }

    @Override
    public ChatRequest.Builder apply(
            @NonNull ChatRequest.Builder chatRequestBuilder,
            @NonNull List<ChatMessage> messages,
            @NonNull List<LlmAsJudgeOutputSchema> schema) {
        if (messages.isEmpty()) {
            return chatRequestBuilder;
        }

        var formattedInstruction = INSTRUCTION.formatted(generateJsonExample(schema),
                generateJsonDescriptions(schema));
        var lastSystemMessageIndex = lastIndexOf(messages, SystemMessage.class);

        // A rule with a system message keeps its instructions there, so the output format joins them.
        if (lastSystemMessageIndex != -1 || alwaysInSystemMessage) {
            var messagesWithInstruction = new ArrayList<>(messages);
            if (lastSystemMessageIndex == -1) {
                messagesWithInstruction.addFirst(SystemMessage.from(formattedInstruction));
            } else {
                var systemMessage = (SystemMessage) messages.get(lastSystemMessageIndex);
                messagesWithInstruction.set(lastSystemMessageIndex,
                        SystemMessage.from("%s\n\n%s".formatted(systemMessage.text(), formattedInstruction)));
            }
            // The last user message goes last, as it always did: chat templates that need the system message
            // first reject a rule saved with its user message ahead of it.
            var lastUserMessageIndex = lastIndexOf(messagesWithInstruction, UserMessage.class);
            if (lastUserMessageIndex != -1) {
                messagesWithInstruction.add(messagesWithInstruction.remove(lastUserMessageIndex));
            }
            return chatRequestBuilder.messages(messagesWithInstruction);
        }

        String instruction = "\n\n" + formattedInstruction;

        // Create a mutable copy to work with
        List<ChatMessage> modifiableMessages = new ArrayList<>(messages);

        int lastUserMessageIndex = -1;
        for (int i = modifiableMessages.size() - 1; i >= 0; i--) {
            if (modifiableMessages.get(i) instanceof UserMessage) {
                lastUserMessageIndex = i;
                break;
            }
        }

        if (lastUserMessageIndex != -1) {
            UserMessage userMessage = (UserMessage) modifiableMessages.get(lastUserMessageIndex);
            UserMessage modifiedUserMessage;

            // Check if this is a simple text message (original behavior)
            if (userMessage.contents() == null || userMessage.contents().isEmpty()) {
                // Simple text message: use singleText()
                String newContent = userMessage.singleText() + instruction;
                modifiedUserMessage = UserMessage.from(newContent);
            } else {
                // Multimodal message: extract text parts, append instruction, and rebuild
                List<Content> originalContents = new ArrayList<>(userMessage.contents());

                // Find and concatenate all text content
                String allTextContent = originalContents.stream()
                        .filter(content -> content instanceof TextContent)
                        .map(content -> ((TextContent) content).text())
                        .collect(Collectors.joining("\n"));

                // Append the instruction to the text
                String newTextContent = allTextContent + instruction;

                // Rebuild the message: keep all non-text content, replace text with updated text
                List<Content> newContents = new ArrayList<>();
                newContents.add(TextContent.from(newTextContent));

                // Add all non-text content (images, videos, etc.)
                originalContents.stream()
                        .filter(content -> !(content instanceof TextContent))
                        .forEach(newContents::add);

                modifiedUserMessage = UserMessage.from(newContents);
            }

            // Remove the original user message
            modifiableMessages.remove(lastUserMessageIndex);
            // Add the modified user message to the end
            modifiableMessages.add(modifiedUserMessage);

            // Update the request builder with the new message list
            chatRequestBuilder.messages(modifiableMessages);
        }

        return chatRequestBuilder;
    }

    private String generateJsonExample(List<LlmAsJudgeOutputSchema> schema) {
        ObjectNode root = JsonNodeFactory.instance.objectNode();
        for (LlmAsJudgeOutputSchema scoreDefinition : schema) {
            ObjectNode scoreNode = root.putObject(scoreDefinition.name());
            switch (scoreDefinition.type()) {
                case BOOLEAN :
                    scoreNode.put("score", true);
                    break;
                case INTEGER :
                    scoreNode.put("score", 1);
                    break;
                case DOUBLE :
                    scoreNode.put("score", 1.0);
                    break;
                case CATEGORICAL :
                    // Rule validation keeps categorical scores off chat judges.
                    throw new BadRequestException("Categorical scores need a decisions model, score '%s'"
                            .formatted(scoreDefinition.name()));
            }
            scoreNode.put("reason", "A brief explanation for the score.");
        }

        try {
            return OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Error generating JSON example", e);
        }
    }

    private static int lastIndexOf(List<ChatMessage> messages, Class<? extends ChatMessage> type) {
        return IntStream.range(0, messages.size())
                .map(index -> messages.size() - 1 - index)
                .filter(index -> type.isInstance(messages.get(index)))
                .findFirst()
                .orElse(-1);
    }

    private String generateJsonDescriptions(List<LlmAsJudgeOutputSchema> schema) {
        return schema.stream()
                .map(scoreDefinition -> String.format(
                        "- %s: %s",
                        scoreDefinition.name(),
                        scoreDefinition.description()))
                .collect(Collectors.joining("\n"));
    }
}
