package com.comet.opik.utils;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.databind.type.CollectionType;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.google.common.annotations.VisibleForTesting;
import dev.langchain4j.model.openai.internal.chat.Message;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@UtilityClass
@Slf4j
public class JsonUtils {

    /**
     * ObjectMapper for internal JSON processing.
     * Initialized with minimal defaults (20MB) and reconfigured by OpikApplication
     * during startup to match config.yml settings.
     */
    private static volatile ObjectMapper MAPPER;

    static {
        MAPPER = createConfiguredMapper(StreamReadConstraints.DEFAULT_MAX_STRING_LEN, -1L);
        log.info("JsonUtils initialized with default maxStringLength: '{}', maxDocumentLength: unlimited",
                StreamReadConstraints.DEFAULT_MAX_STRING_LEN);
    }

    /**
     * Configures JsonUtils with the limits from config.yml.
     * Called by OpikApplication during startup.
     *
     * @param maxStringLength   Maximum single string value length in bytes
     * @param maxDocumentLength Maximum whole-document length in bytes ({@code <= 0} means unlimited)
     */
    public static synchronized void configure(int maxStringLength, long maxDocumentLength) {
        MAPPER = createConfiguredMapper(maxStringLength, maxDocumentLength);
        log.info("JsonUtils configured with maxStringLength: '{}' bytes ('{}'MB), maxDocumentLength: '{}' bytes",
                maxStringLength, maxStringLength / 1024 / 1024, maxDocumentLength);
    }

    /**
     * Creates and configures an ObjectMapper with the specified limits.
     * This configuration matches the Dropwizard ObjectMapper setup in OpikApplication.
     *
     * @param maxStringLength   Maximum single string value length in bytes
     * @param maxDocumentLength Maximum whole-document length in bytes ({@code <= 0} means unlimited)
     * @return Configured ObjectMapper instance
     */
    @VisibleForTesting
    static ObjectMapper createConfiguredMapper(int maxStringLength, long maxDocumentLength) {
        ObjectMapper mapper = new ObjectMapper();

        // Basic configuration matching Dropwizard defaults
        mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        mapper.setPropertyNamingStrategy(PropertyNamingStrategies.SnakeCaseStrategy.INSTANCE);
        mapper.configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false);
        mapper.configure(SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS, false);
        mapper.configure(SerializationFeature.INDENT_OUTPUT, false);
        mapper.configure(DeserializationFeature.ACCEPT_EMPTY_STRING_AS_NULL_OBJECT, false);
        mapper.enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS.mappedFeature());

        // Register JavaTimeModule for proper date/time handling
        mapper.registerModule(new JavaTimeModule()
                .addDeserializer(BigDecimal.class, JsonBigDecimalDeserializer.INSTANCE)
                .addDeserializer(Message.class, OpenAiMessageJsonDeserializer.INSTANCE)
                .addDeserializer(Duration.class, StrictDurationDeserializer.INSTANCE));

        applyStreamReadConstraints(mapper, maxStringLength, maxDocumentLength);

        return mapper;
    }

    /**
     * Applies the JSON stream-read size limits to {@code mapper}'s factory. NOTE: {@code maxDocumentLength}
     * is enforced only on parser buffer refills (stream/reader input, e.g. the HTTP request body) - a fully
     * in-memory {@code String}/{@code byte[]} read bypasses it; {@code maxStringLength} applies to both.
     */
    public static void applyStreamReadConstraints(@NonNull ObjectMapper mapper, int maxStringLength,
            long maxDocumentLength) {
        StreamReadConstraints readConstraints = StreamReadConstraints.builder()
                .maxStringLength(maxStringLength)
                .maxDocumentLength(maxDocumentLength)
                .build();
        mapper.getFactory().setStreamReadConstraints(readConstraints);
    }

    /**
     * Gets the shared ObjectMapper instance.
     *
     * @return The configured ObjectMapper
     */
    public static ObjectMapper getMapper() {
        return MAPPER;
    }

    /**
     * Creates a new empty ObjectNode.
     *
     * @return A new ObjectNode instance
     */
    public static ObjectNode createObjectNode() {
        return MAPPER.createObjectNode();
    }

    /**
     * Shallow-merges object {@code overrides} on top of {@code base}, returning a new object node.
     * Keys present in {@code overrides} are added/replaced; keys only in {@code base} are preserved.
     * <p>
     * Only object overrides are mergeable: a {@code null}, scalar, or array {@code overrides} is ignored
     * and {@code base} is returned unchanged, so a non-object value can never be propagated into storage
     * (which would violate the object-shaped metadata contract the callers/UI rely on). Likewise a
     * non-object {@code base} is discarded rather than merged onto.
     */
    public static JsonNode merge(JsonNode base, JsonNode overrides) {
        if (overrides == null || !overrides.isObject()) {
            return base;
        }
        ObjectNode result = MAPPER.createObjectNode();
        if (base != null && base.isObject()) {
            result.setAll((ObjectNode) base);
        }
        result.setAll((ObjectNode) overrides);
        return result;
    }

    /**
     * Creates a new empty ArrayNode.
     *
     * @return A new ArrayNode instance
     */
    public static ArrayNode createArrayNode() {
        return MAPPER.createArrayNode();
    }

    /**
     * Converts a Java object to a JsonNode.
     *
     * @param value The Java object to convert
     * @return The JsonNode representation
     */
    public static JsonNode valueToTree(@NonNull Object value) {
        return MAPPER.valueToTree(value);
    }

    /**
     * Converts a JsonNode to a Java object of the specified type.
     *
     * @param node The JsonNode to convert
     * @param valueType The target class type
     * @return The converted Java object
     */
    public static <T> T treeToValue(@NonNull JsonNode node, @NonNull Class<T> valueType) {
        try {
            return MAPPER.treeToValue(node, valueType);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Serializes a value to a byte array.
     *
     * @param value The value to serialize
     * @return The serialized byte array
     */
    public static byte[] writeValueAsBytes(@NonNull Object value) {
        try {
            return MAPPER.writeValueAsBytes(value);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Converts a JsonNode to a Java object of the specified type, refusing what a lenient read would let through: an
     * unknown property, and a fraction where a whole number is expected, which is otherwise truncated.
     *
     * @param node The JsonNode to convert
     * @param valueType The target class type
     * @return The converted Java object
     * @throws UncheckedIOException wrapping the {@link com.fasterxml.jackson.databind.JsonMappingException} that
     *                              names the refused property
     */
    public static <T> T readValueStrictly(@NonNull JsonNode node, @NonNull Class<T> valueType) {
        try {
            return strictReader(MAPPER.readerFor(valueType)).readValue(node);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /**
     * Reads a JsonNode over an existing object, such as a builder, with the same refusals as
     * {@link #readValueStrictly}.
     *
     * @param node The JsonNode to read
     * @param target The object to update
     * @return The updated object
     * @throws UncheckedIOException wrapping the {@link com.fasterxml.jackson.databind.JsonMappingException} that
     *                              names the refused property
     */
    public static <T> T readForUpdatingStrictly(@NonNull JsonNode node, @NonNull T target) {
        try {
            return strictReader(MAPPER.readerForUpdating(target)).readValue(node);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static ObjectReader strictReader(ObjectReader reader) {
        return reader
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    /**
     * A streaming parser over {@code content}, under the shared mapper's read constraints, for reading part of a
     * document without building a tree of all of it.
     */
    public static JsonParser createParser(@NonNull String content) {
        try {
            return MAPPER.getFactory().createParser(content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static JsonNode getJsonNodeFromString(@NonNull String value) {
        try {
            return MAPPER.readTree(value);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Same as {@link #getJsonNodeFromString(String)}, but refuses a string that continues after its first JSON value,
     * such as {@code [1] According to the report}, instead of ignoring the rest.
     */
    public static JsonNode getJsonNodeFromWholeString(@NonNull String value) {
        try {
            return MAPPER.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(value);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static JsonNode getJsonNodeFromStringWithFallback(@NonNull String value) {
        try {
            return getJsonNodeFromString(value);
        } catch (UncheckedIOException e) {
            return TextNode.valueOf(value);
        }
    }

    public static JsonNode getJsonNodeFromString(@NonNull InputStream value) {
        try {
            return MAPPER.readTree(value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String getStringOrDefault(JsonNode jsonNode) {
        return Optional.ofNullable(jsonNode).map(JsonNode::toString).orElse("");
    }

    public static JsonNode getJsonNodeOrDefault(String str) {
        return Optional.ofNullable(str)
                .filter(s -> !s.isBlank())
                .map(JsonUtils::getJsonNodeFromString)
                .orElse(null);
    }

    public JsonNode readTree(@NonNull Object content) {
        return MAPPER.convertValue(content, JsonNode.class);
    }

    public <T> T readValue(@NonNull String content, @NonNull TypeReference<T> valueTypeRef) {
        try {
            return MAPPER.readValue(content, valueTypeRef);
        } catch (JsonProcessingException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    public <T> T readValue(@NonNull String content, @NonNull Class<T> valueTypeRef) {
        try {
            return MAPPER.readValue(content, valueTypeRef);
        } catch (JsonProcessingException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /**
     * Reads a value ignoring, at every level, the properties its type does not declare. For data that an
     * instance of another version may have written, such as a shared cache entry.
     */
    public <T> T readValueIgnoringUnknownProperties(@NonNull String content, @NonNull Class<T> valueType) {
        try {
            return MAPPER.readerFor(valueType)
                    .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(content);
        } catch (JsonProcessingException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    public <T> T readValue(@NonNull InputStream inputStream, @NonNull TypeReference<T> valueTypeRef) {
        try {
            return MAPPER.readValue(inputStream, valueTypeRef);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    public <T> T readValue(@NonNull byte[] content, @NonNull Class<T> valueTypeRef) {
        try {
            return MAPPER.readValue(content, valueTypeRef);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    public <T> T readCollectionValue(@NonNull String content, @NonNull Class<? extends Collection> collectionClass,
            @NonNull Class<?> valueClass) {
        return readCollectionValue(content,
                MAPPER.getTypeFactory().constructCollectionType(collectionClass, valueClass));
    }

    public <T> T readCollectionValue(@NonNull String content, @NonNull CollectionType collectionType) {
        try {
            return MAPPER.readValue(content, collectionType);
        } catch (JsonProcessingException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    public <T> String writeListOrDefaultEmpty(List<T> list) {
        return writeValueAsString(list == null ? List.of() : list);
    }

    public String writeValueAsString(@NonNull Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    public void writeValueAsString(@NonNull ByteArrayOutputStream baos, @NonNull Object value) {
        try {
            MAPPER.writeValue(baos, value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void writeValue(@NonNull Writer writer, @NonNull Object value) {
        try {
            MAPPER.writeValue(writer, value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void writeValue(@NonNull OutputStream outputStream, @NonNull Object value) {
        try {
            MAPPER.writeValue(outputStream, value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Serialized character (UTF-16) length of a node without materializing its JSON string — the node is
     * streamed through a counting writer, so a large field costs O(1) transient heap rather than a full
     * copy. A {@code null} or JSON-null node counts as 0. Use {@link #getSerializedLengthInBytes} to
     * enforce byte-denominated limits.
     */
    public long getSerializedLength(JsonNode node) {
        if (node == null || node.isNull()) {
            return 0L;
        }
        var counter = new CountingWriter();
        writeValue(counter, node);
        return counter.getCount();
    }

    /**
     * Serialized UTF-8 byte length of a node without materializing its JSON — the node is streamed through
     * a counting output stream, so a large field costs O(1) transient heap rather than a full copy. This
     * is the byte-accurate variant of {@link #getSerializedLength}, for enforcing byte-denominated caps
     * (where non-ASCII text makes the byte count exceed the character count). A {@code null} or JSON-null
     * node counts as 0.
     */
    public long getSerializedLengthInBytes(JsonNode node) {
        if (node == null || node.isNull()) {
            return 0L;
        }
        var counter = new CountingOutputStream();
        writeValue(counter, node);
        return counter.getCount();
    }

    public <T> T readJsonFile(@NonNull String fileName, @NonNull TypeReference<T> valueTypeRef) throws IOException {
        try (InputStream inputStream = JsonUtils.class.getClassLoader().getResourceAsStream(fileName)) {
            if (inputStream == null) {
                throw new FileNotFoundException("Resource not found: '%s'".formatted(fileName));
            }
            return MAPPER.readValue(inputStream, valueTypeRef);
        }
    }

    public <T> T convertValue(@NonNull Object fromValue, @NonNull TypeReference<T> toValueTypeRef) {
        return MAPPER.convertValue(fromValue, toValueTypeRef);
    }

    public static JsonNode prependField(
            JsonNode jsonNode,
            @NonNull String fieldName,
            String fieldValue) {
        if (StringUtils.isBlank(fieldValue)) {
            return jsonNode;
        }

        TextNode valueNode = MAPPER.getNodeFactory().textNode(fieldValue);
        return prependField(jsonNode, fieldName, valueNode);
    }

    public static JsonNode prependField(
            JsonNode jsonNode,
            @NonNull String fieldName,
            List<String> fieldValues) {
        if (CollectionUtils.isEmpty(fieldValues)) {
            return jsonNode;
        }

        ArrayNode arrayNode = MAPPER.createArrayNode();
        fieldValues.forEach(arrayNode::add);

        return prependField(jsonNode, fieldName, arrayNode);
    }

    private static JsonNode prependField(
            JsonNode jsonNode,
            @NonNull String fieldKey,
            @NonNull JsonNode fieldValue) {
        ObjectNode result = MAPPER.createObjectNode();
        result.set(fieldKey, fieldValue);

        return copyJsonNode(jsonNode, result);
    }

    private static ObjectNode copyJsonNode(JsonNode jsonNode, @NonNull ObjectNode result) {
        if (jsonNode != null && jsonNode.isObject()) {
            result.setAll((ObjectNode) jsonNode);
        }

        return result;
    }
}
