package com.comet.opik.domain.topics;

import com.comet.opik.infrastructure.inference.InferenceJson;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseTransformerV2;
import com.github.tomakehurst.wiremock.http.HttpHeader;
import com.github.tomakehurst.wiremock.http.HttpHeaders;
import com.github.tomakehurst.wiremock.http.Response;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

/**
 * opik-inference's {@code /v1/embed} for the topics tests, as a WireMock transformer: it answers every input with
 * {@link TopicVectorsFixtures#rawVector} of its text, or zeros for the {@link #zeroes} text. It can throttle one call,
 * delay every call, answer another dimension count, refuse the calls that hold one input, or fail every call of one
 * workspace. A WireMock answer is built on WireMock's own thread, so a test's {@link #beforeAnswer} hook runs while the
 * app waits for the call.
 */
public final class TopicEmbedStub implements ResponseTransformerV2 {

    public static final String PATH = "/v1/embed";
    private static final String NAME = "topic-embed-stub";
    private static final String REFUSED = "{\"error\":{\"code\":\"invalid_request\",\"message\":\"m\"}}";
    private static final String THROTTLED = "{\"error\":{\"code\":\"quota_exceeded\",\"message\":\"m\","
            + "\"retryable\":true}}";

    private final AtomicInteger calls = new AtomicInteger();
    private final Map<String, AtomicInteger> callsByOrg = new ConcurrentHashMap<>();
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private volatile int throttleCall;
    private volatile Duration delay = Duration.ZERO;
    private volatile String zeroText;
    private volatile String refusedInput;
    private volatile int dimensions = TopicEmbedding.DIMENSIONS;
    private volatile Runnable beforeAnswer;
    private volatile String failOrg;
    private volatile int failStatus;
    private volatile String failBody;

    /** The stub mapping that routes {@code /v1/embed} to this transformer. */
    public static MappingBuilder mapping() {
        return post(urlEqualTo(PATH)).willReturn(aResponse().withTransformers(NAME));
    }

    public void reset() {
        calls.set(0);
        callsByOrg.clear();
        requests.clear();
        throttleCall = 0;
        delay = Duration.ZERO;
        zeroText = null;
        refusedInput = null;
        dimensions = TopicEmbedding.DIMENSIONS;
        beforeAnswer = null;
        failOrg = null;
    }

    /** Answers call number {@code call} (from 1) with a retryable 429. */
    public void throttle(int call) {
        throttleCall = call;
    }

    public void delay(Duration delay) {
        this.delay = delay;
    }

    /** Embeds {@code text} as a zero vector. */
    public void zeroes(String text) {
        zeroText = text;
    }

    /** Refuses (a 400) every call whose inputs hold {@code input}. */
    public void refuse(String input) {
        refusedInput = input;
    }

    public void dimensions(int dimensions) {
        this.dimensions = dimensions;
    }

    /** Runs before each answer; {@code null} for none. */
    public void beforeAnswer(Runnable hook) {
        beforeAnswer = hook;
    }

    /** Answers every call for {@code orgId} with {@code status} and {@code body}. */
    public void fail(String orgId, int status, String body) {
        failStatus = status;
        failBody = body;
        failOrg = orgId;
    }

    /** Refuses every call for {@code orgId}, as a 400 {@code invalid_request}. */
    public void refuseAll(String orgId) {
        fail(orgId, 400, REFUSED);
    }

    public int calls() {
        return calls.get();
    }

    public int callsFor(String orgId) {
        return callsByOrg.getOrDefault(orgId, new AtomicInteger()).get();
    }

    /** The request bodies, in the order the calls came. */
    public List<JsonNode> requests() {
        return List.copyOf(requests);
    }

    @Override
    public Response transform(Response response, ServeEvent serveEvent) {
        var request = json(serveEvent.getRequest().getBodyAsString());
        int call = calls.incrementAndGet();
        requests.add(request);
        var orgId = request.path("org_id").asText();
        callsByOrg.computeIfAbsent(orgId, key -> new AtomicInteger()).incrementAndGet();
        var hook = beforeAnswer;
        if (hook != null) {
            hook.run();
        }
        if (!delay.isZero()) {
            Mono.delay(delay).block();
        }
        var inputs = new ArrayList<String>();
        request.path("inputs").forEach(input -> inputs.add(input.asText()));
        if (call == throttleCall) {
            return answer(response, 429, THROTTLED);
        }
        if (orgId.equals(failOrg)) {
            return answer(response, failStatus, failBody);
        }
        if (refusedInput != null && inputs.contains(refusedInput)) {
            return answer(response, 400, REFUSED);
        }
        var body = InferenceJson.MAPPER.createObjectNode();
        body.put("request_id", "r").put("cache_hit", false).put("latency_ms", 1);
        body.putObject("usage").put("input_tokens", 1).put("output_tokens", 0);
        var result = body.putObject("result");
        result.put("dimensions", dimensions);
        var embeddings = result.putArray("embeddings");
        for (var text : inputs) {
            var raw = text.equals(zeroText)
                    ? new float[TopicEmbedding.DIMENSIONS]
                    : TopicVectorsFixtures.rawVector(text);
            if (dimensions != TopicEmbedding.DIMENSIONS) {
                raw = Arrays.copyOf(raw, dimensions);
            }
            var vector = embeddings.addArray();
            for (float value : raw) {
                vector.add(value);
            }
        }
        return answer(response, 200, body.toString());
    }

    private static Response answer(Response response, int status, String body) {
        return Response.Builder.like(response).but().status(status)
                .headers(new HttpHeaders(new HttpHeader("Content-Type", "application/json")))
                .body(body)
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public boolean applyGlobally() {
        return false;
    }

    private static JsonNode json(String body) {
        try {
            return InferenceJson.MAPPER.readTree(body.getBytes(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
