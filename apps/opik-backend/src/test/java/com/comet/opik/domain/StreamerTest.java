package com.comet.opik.domain;

import com.comet.opik.api.Trace;
import com.comet.opik.infrastructure.RedactionConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.redaction.JsonNodeRedactor;
import com.comet.opik.infrastructure.redaction.RedactionRule;
import com.comet.opik.infrastructure.redaction.RedactionRules;
import com.comet.opik.infrastructure.redaction.RedactionService;
import com.comet.opik.utils.AsyncUtils;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.Offload;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.google.inject.OutOfScopeException;
import com.google.inject.ProvisionException;
import jakarta.inject.Provider;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Streamer")
class StreamerTest {

    private static final String STORED = "{\"prompt\":\"refund for john.doe@example.com\"}";

    private static final RedactionRules RULES = new RedactionRules(List.of(
            RedactionRule.of("(?<![\\w.+-])[\\w.+-]+@[\\w-]+\\.[\\w.]+", "[EMAIL]")));

    private static Trace traceWith(com.fasterxml.jackson.databind.JsonNode input) {
        return Trace.builder()
                .id(UUID.randomUUID())
                .projectName("project")
                .name("trace")
                .input(input)
                .build();
    }

    @Test
    @DisplayName("a streamed DTO is not copied, because conversion already built a tree of its own")
    void aStreamedDtoIsNotCopied() {
        var trace = traceWith(JsonUtils.getJsonNodeFromString(STORED));

        var tree = JsonUtils.readTree(trace);

        assertThat(Streamer.copyIfShared(tree, trace)).isSameAs(tree);
    }

    @Test
    @DisplayName("an item that is itself a tree is copied, since rewriting it in place would rewrite the item")
    void anItemThatIsItselfATreeIsCopied() {
        var node = JsonUtils.getJsonNodeFromString(STORED);

        var copy = Streamer.copyIfShared(node, node);

        assertThat(copy).isNotSameAs(node).isEqualTo(node);
    }

    @Test
    @DisplayName("rewriting the streamed tree in place leaves the item it was built from untouched")
    void rewritingTheStreamedTreeLeavesTheItemUntouched() {
        // What the dropped deepCopy was guarding against. convertValue serializes the item into a TokenBuffer
        // and reads it back, so no node is shared - including the JsonNode the DTO carries, which is the one
        // that would have been rewritten under the item's feet.
        var stored = JsonUtils.getJsonNodeFromString(STORED);
        var trace = traceWith(stored);

        var tree = JsonUtils.readTree(trace);
        assertThat(tree.get("input")).isNotSameAs(stored);

        JsonNodeRedactor.redact(Streamer.copyIfShared(tree, trace), RULES, Trace.class);

        assertThat(tree.get("input").toString()).contains("[EMAIL]");
        assertThat(trace.input().toString()).isEqualTo(stored.toString()).contains("john.doe@example.com");
    }

    @Nested
    @DisplayName("resolving the rules for a stream")
    class ResolveRules {

        private static final String RULES_JSON = "[{\"regex\":\"[\\\\w.]+@[\\\\w.]+\",\"replace\":\"[EMAIL]\"}]";

        private static RedactionService enabledService() {
            var config = new RedactionConfig();
            config.setEnabled(true);
            config.setRules(RULES_JSON);
            return new RedactionService(config);
        }

        private static Streamer streamerWhoseContextThrows(RedactionService service, RuntimeException failure) {
            Provider<RequestContext> provider = () -> {
                throw failure;
            };
            return new Streamer(service, provider);
        }

        /** What Guice actually raises for a request-scoped binding read off the request thread. */
        private static ProvisionException outsideRequestScope() {
            return new ProvisionException("Unable to provision", new OutOfScopeException("Cannot access scoped"));
        }

        @Test
        @DisplayName("a missing request scope falls back to the unknown-caller policy")
        void aMissingRequestScopeFallsBackToTheUnknownCallerPolicy() {
            var rules = streamerWhoseContextThrows(enabledService(), outsideRequestScope()).resolveRules();

            assertThat(rules.isEmpty()).isFalse();
            assertThat(rules.apply("mail john.doe@example.com")).isEqualTo("mail [EMAIL]");
        }

        @Test
        @DisplayName("with the feature off the fallback is never reached, so a stream costs nothing")
        void withTheFeatureOffTheFallbackIsNeverReached() {
            // The provider would throw if it were consulted at all; that it is not is the guarantee.
            var streamer = streamerWhoseContextThrows(RedactionService.disabled(), outsideRequestScope());

            assertThat(streamer.resolveRules().isEmpty()).isTrue();
        }

        @Test
        @DisplayName("a ProvisionException that is not a missing scope propagates instead of masking a defect")
        void aProvisionExceptionThatIsNotAMissingScopePropagates() {
            // The reason the catch inspects the cause: a provider bug or a fault in isRedactResponse() answered
            // with the unknown-caller policy would come back as a successful redacted stream, hiding it.
            var failure = new ProvisionException("Unable to provision", new IllegalStateException("provider bug"));

            assertThatThrownBy(() -> streamerWhoseContextThrows(enabledService(), failure).resolveRules())
                    .isSameAs(failure);
        }
    }

    @Nested
    @DisplayName("where each row is written")
    class WhereRowsAreWritten {

        /** Records the thread Jackson serializes it on, which is the thread the row is written on. */
        static final class Row {
            private final int id;
            private final List<Thread> writers;

            Row(int id, List<Thread> writers) {
                this.id = id;
                this.writers = writers;
            }

            @JsonProperty
            public int getId() {
                writers.add(Thread.currentThread());
                return id;
            }
        }

        @Test
        @DisplayName("a stream resumed on the request scheduler writes each row on a request virtual thread")
        void aResumedStreamWritesEachRowOnARequestVirtualThread() throws InterruptedException {
            var client = Schedulers.newSingle("streamer-test-client");
            try {
                var writers = new CopyOnWriteArrayList<Thread>();
                var done = new CountDownLatch(1);
                var requestContext = RequestContext.builder()
                        .userName(RandomStringUtils.secure().nextAlphanumeric(10))
                        .workspaceId(RandomStringUtils.secure().nextAlphanumeric(10))
                        .workspaceName(RandomStringUtils.secure().nextAlphanumeric(10))
                        .build();
                // As a streaming resource builds it: rows from a client thread, resumed, then the request context
                var rows = Flux.range(0, 3)
                        .map(id -> new Row(id, writers))
                        .publishOn(client)
                        .transform(Offload::resumeOriginal)
                        .transform(Offload::subscribeOnOriginal)
                        .contextWrite(ctx -> AsyncUtils.setRequestContext(ctx, requestContext));

                new Streamer(new RedactionService(new RedactionConfig()), () -> requestContext)
                        .getOutputStream(rows, done::countDown);

                assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(writers).hasSize(3)
                        .allMatch(Thread::isVirtual)
                        .allMatch(thread -> thread.getName().startsWith("offload-request-"));
            } finally {
                client.dispose();
            }
        }
    }
}
