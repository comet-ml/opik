package com.comet.opik.domain.topics;

import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

/**
 * The 60 planted traces under {@code src/test/resources/topics/nightly/}: invented questions about a car's tire
 * pressure, with their vectors, that the nightly tests plant a new theme with.
 */
public final class TopicsNightlyFixture {

    static final int DIMENSIONS = TopicEmbedding.DIMENSIONS;
    /** How many traces the fixture plants. */
    public static final int PLANTED = 60;
    private static final String DIR = "/topics/nightly/";

    final String[] intents;
    final float[] vectors;

    private TopicsNightlyFixture() {
        var traces = json("traces.json").get("traces");
        intents = new String[traces.size()];
        for (int i = 0; i < traces.size(); i++) {
            intents[i] = traces.get(i).get("intent").asText();
        }
        vectors = floats("traces.f32");
    }

    public static TopicsNightlyFixture load() {
        return new TopicsNightlyFixture();
    }

    /** The planted traces' texts, as a theme's traces would show them. */
    public List<String> intents() {
        return List.of(intents);
    }

    /** The planted traces {@code [from, from + count)} as the project's vectors, created on {@code day} a minute apart. */
    public List<TopicVector> planted(String workspaceId, UUID projectId, int from, int count, LocalDate day) {
        var dayStart = day.atStartOfDay(ZoneOffset.UTC).toInstant();
        return IntStream.range(from, from + count)
                .mapToObj(i -> vector(workspaceId, projectId, i, dayStart.plusSeconds(60L * i)))
                .toList();
    }

    /** Planted trace {@code i} as a new trace's vector of the project, created at {@code createdAt}. */
    public TopicVector vector(String workspaceId, UUID projectId, int i, Instant createdAt) {
        return TopicVector.builder()
                .workspaceId(workspaceId)
                .projectId(projectId)
                .task(TopicEmbedding.SUMMARY_TASK)
                .traceId(TopicsTestData.newId())
                .traceCreatedAt(createdAt)
                .taskVersion(1)
                .embedModel(TopicEmbedding.MODEL)
                .embedDimensions(TopicEmbedding.DIMENSIONS)
                .text(intents[i])
                .vector(Arrays.copyOfRange(vectors, i * DIMENSIONS, (i + 1) * DIMENSIONS))
                .build();
    }

    /** The unit mean of the planted vectors: the theme's centre. */
    public float[] centre() {
        var sum = new double[DIMENSIONS];
        for (int i = 0; i < PLANTED; i++) {
            for (int t = 0; t < DIMENSIONS; t++) {
                sum[t] += vectors[i * DIMENSIONS + t];
            }
        }
        double norm = Math.sqrt(Arrays.stream(sum).map(value -> value * value).sum());
        var out = new float[DIMENSIONS];
        for (int t = 0; t < DIMENSIONS; t++) {
            out[t] = (float) (sum[t] / norm);
        }
        return out;
    }

    /** The planted trace nearest to {@link #centre()}. */
    public int nearestToCentre() {
        var centre = centre();
        int best = 0;
        double bestDot = -2;
        for (int i = 0; i < PLANTED; i++) {
            double dot = 0;
            for (int t = 0; t < DIMENSIONS; t++) {
                dot += (double) vectors[i * DIMENSIONS + t] * centre[t];
            }
            if (dot > bestDot) {
                bestDot = dot;
                best = i;
            }
        }
        return best;
    }

    private static JsonNode json(String name) {
        try {
            return JsonUtils.getMapper().readTree(bytes(name));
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
        try (InputStream stream = TopicsNightlyFixture.class.getResourceAsStream(DIR + name)) {
            if (stream == null) {
                throw new IllegalStateException("missing fixture file '%s'".formatted(name));
            }
            return stream.readAllBytes();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
