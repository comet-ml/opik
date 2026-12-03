package com.comet.opik.domain.topics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The fixture under {@code src/test/resources/topics/fixture/}: one small window of synthetic trace summaries and,
 * for it, the expected output of each step of the discovery run. {@code generate.py} there regenerates the expected
 * outputs; its docstring lists the inputs.
 */
public final class TopicsFixture {

    static final int DIMENSIONS = TopicEmbedding.DIMENSIONS;
    private static final String DIR = "/topics/fixture/";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    final Instant night;
    final List<UUID> traceIds = new ArrayList<>();
    final List<Instant> createdAt = new ArrayList<>();
    final String[] intents;
    final float[] vectors;
    final float[] centres;
    /** The unit centres of the backend's grouping ({@code java_kmeans.json}). */
    final float[] discoveryCentres;
    final JsonNode expected;
    /** The recorded author answer on scikit-learn's grouping, in the per-cluster form the service reads. */
    final JsonNode answer;
    /** The same answer on the backend's grouping, in the per-cluster form. */
    final JsonNode discoveryAnswer;
    /** The backend's k-means grouping of the window, per unique text, that {@code expected.json} was built on. */
    final int[] javaGroups;

    /** The fixture's traces, for a test outside this package to seed its projects with. */
    public TopicsTestData.Traces traces() {
        return new TopicsTestData.Traces(traceIds, createdAt, intents, vectors, night);
    }

    /** The recorded discovery answer, for a test outside this package to stub opik-inference with. */
    public JsonNode discoveryAnswer() {
        return discoveryAnswer;
    }

    private TopicsFixture() {
        var window = json("window.json");
        night = Instant.parse(window.get("night").asText());
        var traces = window.get("traces");
        intents = new String[traces.size()];
        for (int i = 0; i < traces.size(); i++) {
            traceIds.add(UUID.fromString(traces.get(i).get("id").asText()));
            createdAt.add(Instant.parse(traces.get(i).get("created_at").asText()));
            intents[i] = traces.get(i).get("intent").asText();
        }
        vectors = floats("window.f32");
        centres = floats("centres.f32");
        discoveryCentres = floats("discovery_centres.f32");
        expected = json("expected.json");
        answer = assignment(expected.get("answer"));
        discoveryAnswer = assignment(expected.get("discovery").get("answer"));
        javaGroups = ints(json("java_kmeans.json").get("groups"));
    }

    public static TopicsFixture load() {
        return new TopicsFixture();
    }

    /**
     * The expected answer, {@code {topics: [{name, definition, clusters}], other}}, as the per-cluster answer
     * {@code {topics: [{name, definition}], assignment: [{cluster, topic}]}}: each topic's clusters in topic order with
     * its name, then the {@code other} clusters as "-1".
     */
    static JsonNode assignment(JsonNode answer) {
        var out = MAPPER.createObjectNode();
        var topics = out.putArray("topics");
        var assignment = out.putArray("assignment");
        for (int t = 0; t < answer.get("topics").size(); t++) {
            var topic = answer.get("topics").get(t);
            topics.addObject().put("name", topic.get("name").asText())
                    .put("definition", topic.get("definition").asText());
            for (var cluster : topic.get("clusters")) {
                assignment.addObject().put("cluster", cluster.asInt()).put("topic", topic.get("name").asText());
            }
        }
        for (var cluster : answer.get("other")) {
            assignment.addObject().put("cluster", cluster.asInt()).put("topic", AuthorAnswer.OTHER);
        }
        return out;
    }

    public int size() {
        return intents.length;
    }

    int k() {
        return expected.get("k").asInt();
    }

    /** The scikit-learn seed-0 label of every trace, through its text. */
    int[] sklearnTraceLabels(MergedIntents merged) {
        var unique = ints(expected.get("sklearn").get("labels"));
        var out = new int[size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = unique[merged.textOfTrace()[i]];
        }
        return out;
    }

    static int[] ints(JsonNode array) {
        var out = new int[array.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = array.get(i).asInt();
        }
        return out;
    }

    static List<String> strings(JsonNode array) {
        var out = new ArrayList<String>(array.size());
        array.forEach(item -> out.add(item.asText()));
        return out;
    }

    private static JsonNode json(String name) {
        try {
            return MAPPER.readTree(bytes(name));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static float[] floats(String name) {
        var raw = bytes(name);
        var out = new float[raw.length / Float.BYTES];
        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out);
        return out;
    }

    private static byte[] bytes(String name) {
        try (InputStream stream = TopicsFixture.class.getResourceAsStream(DIR + name)) {
            if (stream == null) {
                throw new IllegalStateException("missing fixture file '%s'".formatted(name));
            }
            return stream.readAllBytes();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
