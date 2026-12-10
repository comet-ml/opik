package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.dropwizard.util.Duration;
import io.dropwizard.validation.MaxDuration;
import io.dropwizard.validation.MinDuration;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.commons.collections4.CollectionUtils;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class OnlineScoringConfig {

    public static final String PAYLOAD_FIELD = "message";

    @JsonProperty
    @NotBlank private String consumerGroupName;

    @JsonProperty
    @Min(1) private int consumerBatchSize;

    @Valid @JsonProperty
    @NotNull @MinDuration(value = 100, unit = TimeUnit.MILLISECONDS)
    private Duration poolingInterval;

    @Valid @JsonProperty
    @NotNull @MinDuration(value = 100, unit = TimeUnit.MILLISECONDS)
    @MaxDuration(value = 20, unit = TimeUnit.SECONDS)
    private Duration longPollingDuration;

    @JsonProperty
    @Min(2) private int claimIntervalRatio;

    @Valid @JsonProperty
    @NotNull @MinDuration(value = 1, unit = TimeUnit.MINUTES)
    private Duration pendingMessageDuration;

    @JsonProperty
    @Min(1) @Max(10) private int maxRetries;

    @JsonProperty
    @Min(1000) @Max(10_000_000) private int streamMaxLen;

    @JsonProperty
    @Min(0) @Max(10_000) private int streamTrimLimit;

    @Valid @JsonProperty
    @NotEmpty private List<@NotNull @Valid StreamConfiguration> streams;

    /**
     * Estimated-tokens threshold above which the LLM-as-judge online scorer routes through
     * the agentic-tools path (read/jq/search tools). Sized for 128 K-token model windows;
     * bump higher on larger windows to keep more rules on the cheaper inline path.
     *
     * <p>Floor at 1000 tokens — below that any non-trivial trace would flip onto the
     * tools path, so a typo'd env var (e.g. {@code =1}) would silently put the whole
     * online-scoring fleet on the agentic path. Dropwizard fails fast on startup instead.
     *
     * <p>Field initializer (not {@code @Builder.Default}) so the default applies during
     * Dropwizard's YAML deserialization (no-args constructor), not only via the builder.
     */
    @JsonProperty
    @Min(1000) private int agenticToolsThresholdTokens = 50_000;

    /**
     * Characters-per-token ratio used by {@code estimateTraceContextTokens} to translate
     * the {@code {trace, spans}} serialized JSON length into a token estimate. 4 is the
     * widely cited natural-language English approximation; random/code content runs closer
     * to 2, but the agentic-tools threshold itself has slack so this isn't precision-critical.
     * Configurable so operators can tune for workloads that skew toward code/JSON (lower
     * ratio = more pessimistic estimate = earlier switch to the agentic-tools path).
     */
    @JsonProperty
    @Min(1) private int agenticToolsCharsPerToken = 4;

    /**
     * Maximum total bytes of attachment data that may be injected as multimodal content
     * across a single judge invocation. Every injected attachment is re-sent on every
     * follow-up tool round and on the final structured re-issue, so the cost is
     * multiplicative in the number of rounds. 50 MB (default) accommodates several
     * high-resolution images without blowing context; lower this on memory-constrained
     * deployments.
     *
     * <p>Floor at 1 MB — below that almost no real attachment fits, so a typo'd env var
     * would silently disable attachment injection rather than failing fast. Dropwizard
     * catches the violation on startup instead.
     */
    @JsonProperty
    @Min(1_048_576) private long agenticToolsMaxInjectedBytes = 50L * 1024 * 1024;

    /**
     * Hard heap cap (in MB) on the trace-thread span preload used to size the inline-vs-agentic-tools
     * routing decision. Spans are streamed under this cap; once it is crossed the thread routes to the
     * agentic-tools path (which drills per-trace on demand), so a very large thread is never buffered in
     * full. Below the cap the bounded span list is kept for the inline/enriched path. See OPIK-7454.
     *
     * <p>Bounded to keep the estimate meaningful and heap use predictable: at least 1 MB (below that
     * almost any thread would be treated as oversized) and at most 512 MB.
     */
    @JsonProperty
    @Min(1) @Max(512) private int agenticToolsMaxPreloadMb;

    /**
     * Thread LLM-as-judge reads the thread's trace ids first, then streams the trace bodies only until the routing
     * threshold is crossed; a thread that crosses it loads just the skeleton fields the tools path renders.
     */
    @JsonProperty
    private boolean threadIdsFirstRead;

    /**
     * Trace ids per search while streaming thread bodies under the routing budget. A read that crosses the budget
     * holds at most one chunk beyond it, so smaller bounds the heap tighter at the cost of more searches.
     */
    @JsonProperty
    @Min(1) @Max(2000) private int threadIdsFirstReadChunkSize;

    /**
     * TTL in seconds for S3 presigned download URLs generated by the {@code get_attachment} agentic
     * tool during online scoring. The URL is consumed by the LLM provider within a single tool-call
     * round, so 120 s (default) is ample; raise only if your provider has unusually high latency.
     *
     * <p>Capped at 3600 s — presigned URLs with very long TTLs are a security risk if the URL leaks.
     */
    @JsonProperty
    @Min(1) @Max(3600) private int agenticToolsS3PresignTtlSeconds = 120;

    /**
     * Per-variable substitution cap (in characters) for the agentic-tools / structure-injection paths,
     * shared by the trace- and span-level scorers. ≈ 4 KB chars (~ 1 K tokens) is large enough that a
     * small trace/span input/output renders inline (cheap, no tool round-trip) but small enough that a
     * huge entity doesn't blow context — the agent fetches the rest via the {@code read} tool, or, on the
     * no-tools inline fallback, the value is simply truncated.
     *
     * <p>Floor at 500 chars so a typo'd env var can't truncate every field down to noise. Capped at
     * 100 K chars (~25 K tokens) — above that a single field would dominate the prompt budget, so an
     * operator wanting more should raise the agentic-tools threshold instead. Field initializer (not
     * {@code @Builder.Default}) so the default applies during YAML deserialization too.
     */
    @JsonProperty
    @Min(500) @Max(100_000) private int maxPromptFieldChars = 4_000;

    /**
     * Attachment-upload race tolerance for the {@code {{trace}}} / {@code {{span}}} structures: how many
     * times the (cold) attachment lookup is resubscribed when the entity body references an attachment but
     * no persistent copy is visible yet. This is an interim guard while attachment uploads can still be in
     * flight when scoring is enqueued; a pre-evaluation dispatch delay (OPIK-7224) is intended to replace
     * it. {@code 0} disables retrying (a single best-effort read). See
     * {@code OnlineScoringBaseScorer#listAttachmentsToleratingUploadRace}.
     */
    @JsonProperty
    @Min(0) @Max(20) private int attachmentFetchMaxRetries = 5;

    /**
     * Delay between attachment-lookup retries (see {@link #attachmentFetchMaxRetries}). Worst-case added
     * latency is roughly {@code attachmentFetchMaxRetries × this}, and only for entities that actually
     * expect an attachment. Field initializer supplies the default so the key is optional in YAML.
     */
    @Valid @JsonProperty
    @NotNull @MinDuration(value = 50, unit = TimeUnit.MILLISECONDS)
    @MaxDuration(value = 5, unit = TimeUnit.SECONDS)
    private Duration attachmentFetchRetryDelay = Duration.milliseconds(300);

    /**
     * How long the UI can read why a rule has not scored an experiment trace yet; after it the rule's logs remain the
     * record. Every status written renews it, so it only has to outlast the wait for a message's next delivery: see
     * {@link #isScoringStatusTtlLongEnough()}.
     */
    @Valid @JsonProperty
    @NotNull @MinDuration(value = 1, unit = TimeUnit.HOURS)
    @MaxDuration(value = 1, unit = TimeUnit.DAYS)
    private Duration scoringStatusTtl;

    /**
     * A failed message is redelivered once it has been pending for {@code pendingMessageDuration}, plus up to one
     * claim interval. Twice that duration leaves room for the claim, so a retrying status never expires in between.
     */
    @JsonIgnore
    @AssertTrue(message = "onlineScoring.scoringStatusTtl must be at least twice the pendingMessageDuration of every stream") public boolean isScoringStatusTtlLongEnough() {
        if (scoringStatusTtl == null || pendingMessageDuration == null || CollectionUtils.isEmpty(streams)) {
            return true;
        }
        return streams.stream()
                .filter(Objects::nonNull)
                .map(stream -> stream.pendingMessageDurationOr(pendingMessageDuration))
                .allMatch(pending -> scoringStatusTtl.toMilliseconds() >= 2 * pending.toMilliseconds());
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class StreamConfiguration {
        @JsonProperty
        @NotBlank private String scorer;

        @JsonProperty
        @NotBlank private String streamName;

        @JsonProperty
        @NotBlank private String codec;

        @JsonProperty
        @Min(1) private Integer consumerBatchSize;

        @Valid @JsonProperty
        @MinDuration(value = 100, unit = TimeUnit.MILLISECONDS)
        private Duration poolingInterval;

        @Valid @JsonProperty
        @MinDuration(value = 100, unit = TimeUnit.MILLISECONDS)
        @MaxDuration(value = 20, unit = TimeUnit.SECONDS)
        private Duration longPollingDuration;

        @JsonProperty
        @Min(2) private Integer claimIntervalRatio;

        @Valid @JsonProperty
        @MinDuration(value = 1, unit = TimeUnit.MINUTES)
        private Duration pendingMessageDuration;

        @JsonProperty
        @Min(1) @Max(10) private Integer maxRetries;

        @JsonProperty
        @Min(1000) @Max(10_000_000) private Integer streamMaxLen;

        @JsonProperty
        @Min(0) @Max(10_000) private Integer streamTrimLimit;

        /** This stream's pending message duration, or {@code global} when it sets none. */
        public Duration pendingMessageDurationOr(Duration global) {
            return Optional.ofNullable(pendingMessageDuration).orElse(global);
        }
    }
}
