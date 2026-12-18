package com.comet.opik.domain.attachment;

import com.comet.opik.api.attachment.AttachmentInfo;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Utility class for attachment-related operations.
 * Contains shared constants and helper methods used across attachment processing.
 */
@UtilityClass
@Slf4j
public class AttachmentUtils {

    /**
     * Template for S3 key generation for attachments.
     */
    public static final String KEY_TEMPLATE = "opik/attachment/workspaces/{workspaceId}/projects/{projectId}/{entity_type}s/{entity_id}/files/{file_name}";

    // Names of the fields attachments are stripped from. Each one is the context that starts the attachment filename.
    static final String INPUT_CONTEXT = "input";
    static final String OUTPUT_CONTEXT = "output";
    static final String METADATA_CONTEXT = "metadata";

    private static final String CONTEXT_PATTERN = "(?:%s|%s|%s)".formatted(
            INPUT_CONTEXT, OUTPUT_CONTEXT, METADATA_CONTEXT);

    /**
     * Base pattern for attachment filenames without anchors or brackets.
     * Format: {context}-attachment-{number}-{timestamp}.{extension}
     * Where context is one of: input, output, metadata
     * Uses non-capturing group (?:...) to avoid interfering with other capture groups.
     *
     * Example: input-attachment-1-1234567890.jpg
     */
    private static final String ATTACHMENT_FILENAME_BASE_PATTERN = "%s-attachment-\\d+-\\d+\\.\\w+"
            .formatted(CONTEXT_PATTERN);

    /**
     * A regex pattern that identifies valid filenames for Python SDK-extracted attachments.
     *
     * The pattern matches filenames that adhere to the following format:
     * - Begin with either "input", "output", or "metadata".
     * - Include the suffix "-attachment" followed by two numeric segments separated by a hyphen.
     * - Optionally end with "-sdk".
     * - Have a file extension starting with a period followed by alphanumeric characters.
     *
     * Example valid filenames:
     * - input-attachment-1-1234567890.png
     * - output-attachment-5-1234567890-sdk.json
     */
    private static final String ATTACHMENT_FILENAME_SDK_SUPPORT_PATTERN = "%s-attachment-\\d+-\\d+(?:-sdk)?\\.\\w+"
            .formatted(CONTEXT_PATTERN);

    /**
     * Pattern for validating auto-stripped attachment filenames (whole string match).
     * Uses anchors (^$) to ensure the entire string matches the pattern.
     */
    private static final String AUTO_STRIPPED_FILENAME_PATTERN = "^" + ATTACHMENT_FILENAME_BASE_PATTERN + "$";

    /**
     * Compiled pattern for validating auto-stripped attachment filenames.
     */
    private static final Pattern AUTO_STRIPPED_PATTERN = Pattern.compile(AUTO_STRIPPED_FILENAME_PATTERN);

    /**
     * Pattern for finding attachment references in JSON strings (with brackets).
     * No anchors - used with .find() to locate references anywhere in text.
     * Group 1 captures the filename without brackets.
     *
     * Examples:
     *  - [input-attachment-1-1234567890.jpg]
     *  - [metadata-attachment-1-1704067199000-sdk.pdf]
     *  - "some text [input-attachment-1-123.png] more text"
     */
    private static final Pattern FIND_REFERENCE_PATTERN = Pattern
            .compile("\\[(" + ATTACHMENT_FILENAME_SDK_SUPPORT_PATTERN + ")\\]");

    /**
     * Checks if a filename matches the auto-stripped attachment pattern.
     *
     * @param fileName the filename to check
     * @return true if the filename matches the auto-stripped pattern, false otherwise
     */
    public static boolean isAutoStrippedAttachment(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return false;
        }
        return AUTO_STRIPPED_PATTERN.matcher(fileName).matches();
    }

    /**
     * Filters a list of attachments to only include auto-stripped attachments.
     *
     * @param attachments the list of attachments to filter
     * @return a filtered list containing only auto-stripped attachments
     */
    public static List<AttachmentInfo> filterAutoStrippedAttachments(List<AttachmentInfo> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return List.of();
        }

        return attachments.stream()
                .filter(att -> isAutoStrippedAttachment(att.fileName()))
                .collect(Collectors.toList());
    }

    /**
     * Filters a list of attachments to the auto-stripped ones that an update makes obsolete: the update replaces the
     * field they were stripped from, and none of the new values references them.
     *
     * @param attachments the attachments the entity had before the update
     * @param input the new input, or null if the update keeps the current one
     * @param output the new output, or null if the update keeps the current one
     * @param metadata the new metadata, or null if the update keeps the current one
     * @return a filtered list containing only the obsolete auto-stripped attachments
     */
    static List<AttachmentInfo> filterReplacedAttachments(@NonNull List<AttachmentInfo> attachments,
            JsonNode input, JsonNode output, JsonNode metadata) {
        var candidates = filterReplacedFieldAttachments(attachments, input, output, metadata);
        if (candidates.isEmpty()) {
            return candidates;
        }
        return filterUnreferencedAttachments(candidates, input, output, metadata);
    }

    /**
     * Filters a list of attachments to the auto-stripped ones whose field the update replaces. It only matches the
     * filenames, so it is cheap whatever the size of the new values.
     *
     * @param attachments the attachments the entity had before the update
     * @param input the new input, or null if the update keeps the current one
     * @param output the new output, or null if the update keeps the current one
     * @param metadata the new metadata, or null if the update keeps the current one
     * @return a filtered list containing only the auto-stripped attachments of the replaced fields
     */
    static List<AttachmentInfo> filterReplacedFieldAttachments(@NonNull List<AttachmentInfo> attachments,
            JsonNode input, JsonNode output, JsonNode metadata) {
        return filterAutoStrippedAttachments(attachments).stream()
                .filter(attachment -> switch (StringUtils.substringBefore(attachment.fileName(), "-")) {
                    case INPUT_CONTEXT -> input != null;
                    case OUTPUT_CONTEXT -> output != null;
                    case METADATA_CONTEXT -> metadata != null;
                    default -> false;
                })
                .toList();
    }

    /**
     * Filters a list of attachments to the ones none of the new values references. It parses the new values, so its
     * cost grows with their size.
     *
     * @param attachments the attachments to check
     * @param input the new input, or null if the update keeps the current one
     * @param output the new output, or null if the update keeps the current one
     * @param metadata the new metadata, or null if the update keeps the current one
     * @return a filtered list containing only the attachments no new value references
     */
    static List<AttachmentInfo> filterUnreferencedAttachments(@NonNull List<AttachmentInfo> attachments,
            JsonNode input, JsonNode output, JsonNode metadata) {
        var references = Stream.of(input, output, metadata)
                .filter(Objects::nonNull)
                .flatMap(field -> extractAttachmentReferences(field.toString()).stream())
                .collect(Collectors.toSet());
        return attachments.stream()
                .filter(attachment -> !references.contains(attachment.fileName()))
                .toList();
    }

    /**
     * Extracts all unique attachment references from a JSON string.
     * Finds all patterns matching [filename.ext] where filename follows the auto-stripped format.
     *
     * @param jsonString the JSON string to search for attachment references
     * @return a list of unique attachment filenames (without brackets)
     */
    public static List<String> extractAttachmentReferences(String jsonString) {
        if (jsonString == null || jsonString.isEmpty()) {
            return List.of();
        }

        Set<String> references = new LinkedHashSet<>();
        Matcher matcher = FIND_REFERENCE_PATTERN.matcher(jsonString);

        while (matcher.find()) {
            references.add(matcher.group(1)); // Extract filename without brackets
        }

        return List.copyOf(references);
    }

    /**
     * Wraps a filename in brackets to create an attachment reference.
     *
     * @param filename the filename to wrap (e.g., "input-attachment-1-123.png")
     * @return the wrapped reference (e.g., "[input-attachment-1-123.png]")
     */
    public static String wrapReference(String filename) {
        if (filename == null || filename.isEmpty()) {
            return filename;
        }
        return "[" + filename + "]";
    }

    /**
     * Recursively scans a JsonNode to check if it contains any attachment references.
     * Handles TextNodes that contain JSON strings by parsing and recursing into them.
     *
     * @param node the JsonNode to scan
     * @param objectMapper the ObjectMapper to use for parsing JSON strings
     * @return true if the node or any of its children contain attachment references
     */
    public static boolean containsAttachmentReference(@NonNull JsonNode node, @NonNull ObjectMapper objectMapper) {
        if (node.isNull()) {
            return false;
        }

        if (node.isTextual()) {
            String text = node.asText();
            // First check if the text itself is an attachment reference
            if (FIND_REFERENCE_PATTERN.matcher(text).find()) {
                return true;
            }
            // If it's a JSON string, try to parse it and check recursively
            if (text.startsWith("{") || text.startsWith("[")) {
                try {
                    JsonNode parsed = objectMapper.readTree(text);
                    return containsAttachmentReference(parsed, objectMapper);
                } catch (Exception e) {
                    // Not valid JSON, ignore
                    return false;
                }
            }
            return false;
        }

        if (node.isObject()) {
            var fieldNames = node.fieldNames();
            while (fieldNames.hasNext()) {
                String fieldName = fieldNames.next();
                if (containsAttachmentReference(node.get(fieldName), objectMapper)) {
                    return true;
                }
            }
            return false;
        }

        if (node.isArray()) {
            for (JsonNode element : node) {
                if (containsAttachmentReference(element, objectMapper)) {
                    return true;
                }
            }
            return false;
        }

        return false;
    }

    /**
     * Quick check to see if any of the provided JSON nodes contain attachment references.
     * This is useful for optimization - avoiding expensive operations when there are no attachments to process.
     *
     * @param objectMapper the ObjectMapper to use for parsing JSON strings
     * @param nodes the JsonNodes to check
     * @return true if any node contains attachment references
     */
    public static boolean hasAttachmentReferences(@NonNull ObjectMapper objectMapper, JsonNode... nodes) {
        for (JsonNode node : nodes) {
            if (node != null && containsAttachmentReference(node, objectMapper)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Collects the set of attachment filenames referenced across the provided JSON nodes. Mirrors the
     * recursive walk of {@link #containsAttachmentReference} (including parsing embedded JSON strings), but
     * accumulates every matched filename instead of short-circuiting on the first hit. The returned names
     * are exactly what {@link #hasAttachmentReferences} recognizes as references.
     *
     * @param objectMapper the ObjectMapper to use for parsing JSON strings
     * @param nodes the JsonNodes to scan (e.g. an entity's input/output/metadata)
     * @return the set of referenced attachment filenames (without brackets)
     */
    public static Set<String> collectAttachmentReferences(@NonNull ObjectMapper objectMapper, JsonNode... nodes) {
        Set<String> references = new HashSet<>();
        for (JsonNode node : nodes) {
            if (node != null) {
                collectAttachmentReferences(node, objectMapper, references);
            }
        }
        return references;
    }

    private static void collectAttachmentReferences(JsonNode node, ObjectMapper objectMapper,
            Set<String> references) {
        if (node == null || node.isNull()) {
            return;
        }

        if (node.isTextual()) {
            String text = node.asText();
            Matcher matcher = FIND_REFERENCE_PATTERN.matcher(text);
            while (matcher.find()) {
                references.add(matcher.group(1));
            }
            // If it's a JSON string, parse it and recurse so nested references are collected too.
            if (text.startsWith("{") || text.startsWith("[")) {
                try {
                    collectAttachmentReferences(objectMapper.readTree(text), objectMapper, references);
                } catch (JsonProcessingException e) {
                    // Unexpected: text merely starts with "{"/"[" without being valid JSON. Not fatal — the
                    // outer regex match above still stands — but worth surfacing since it's unusual.
                    log.warn("Failed to parse embedded JSON string while collecting attachment references;"
                            + " skipping nested scan", e);
                }
            }
            return;
        }

        if (node.isObject()) {
            var fieldNames = node.fieldNames();
            while (fieldNames.hasNext()) {
                collectAttachmentReferences(node.get(fieldNames.next()), objectMapper, references);
            }
            return;
        }

        if (node.isArray()) {
            for (JsonNode element : node) {
                collectAttachmentReferences(element, objectMapper, references);
            }
        }
    }

    /**
     * Parses a MIME type string into category and subtype components.
     *
     * @param mimeType the MIME type string (e.g., "image/png", "application/pdf")
     * @return a String array where [0] is the category and [1] is the subtype
     *         Returns ["unknown", "unknown"] if the MIME type is null, empty, or malformed
     */
    public static String[] parseMimeType(String mimeType) {
        if (mimeType == null || mimeType.isEmpty()) {
            return new String[]{"unknown", "unknown"};
        }

        String[] parts = mimeType.split("/", 2);
        if (parts.length != 2) {
            return new String[]{"unknown", "unknown"};
        }

        return parts;
    }

    /**
     * Calculates the decoded byte size from a base64 string.
     * Uses the base64 encoding ratio: 4 base64 chars = 3 bytes of data.
     * Accounts for padding characters (=) at the end.
     *
     * @param base64String the base64-encoded string
     * @return the estimated decoded size in bytes
     */
    public static long calculateBase64DecodedSize(String base64String) {
        if (base64String == null || base64String.isEmpty()) {
            return 0;
        }

        long base64Length = base64String.length();
        long paddingCount = 0;

        if (base64String.endsWith("==")) {
            paddingCount = 2;
        } else if (base64String.endsWith("=")) {
            paddingCount = 1;
        }

        return (base64Length * 3) / 4 - paddingCount;
    }
}
