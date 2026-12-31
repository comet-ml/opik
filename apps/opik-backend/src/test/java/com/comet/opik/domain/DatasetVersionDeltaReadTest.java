package com.comet.opik.domain;

import com.comet.opik.infrastructure.db.IncompleteRowsRetryPolicy;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatasetVersionDeltaReadTest {
    private final IncompleteRowsRetryPolicy retry = new IncompleteRowsRetryPolicy(2, Duration.ofMillis(1),
            Duration.ofMillis(2));

    @Test
    void waitsForCopiedRowsAfterTheEditedRowBecomesVisible() {
        var rows = IntStream.range(0, 10)
                .mapToObj(i -> DatasetItemIdAndHash.builder().itemId(UUID.randomUUID()).build())
                .toList();
        var previous = new ArrayList<>(rows);
        previous.set(0, rows.getFirst().toBuilder().dataHash(1).build());
        var reads = new AtomicInteger();
        var source = Mono.fromSupplier(() -> reads.incrementAndGet() == 1 ? rows.subList(0, 1) : rows);

        var stats = DatasetVersionServiceImpl.calculateDeltaDiff(previous, source, 10, retry, Duration.ofSeconds(60));

        assertThat(stats).isEqualTo(new DatasetVersionDiffStats(0, 1, 0, 9));
        assertThat(reads).hasValue(2);
    }

    @Test
    void doesNotRetryAnIntentionallyEmptyVersion() {
        var reads = new AtomicInteger();
        var source = Mono.fromSupplier(() -> {
            reads.incrementAndGet();
            return List.<DatasetItemIdAndHash>of();
        });

        var previous = List.of(DatasetItemIdAndHash.builder().itemId(UUID.randomUUID()).build());
        var stats = DatasetVersionServiceImpl.calculateDeltaDiff(previous, source, 0, retry, Duration.ofSeconds(60));

        assertThat(stats).isEqualTo(new DatasetVersionDiffStats(0, 0, 1, 0));
        assertThat(reads).hasValue(1);
    }

    @Test
    void stopsAfterTheConfiguredNumberOfRetries() {
        var reads = new AtomicInteger();
        var source = Mono.fromSupplier(() -> {
            reads.incrementAndGet();
            return List.<DatasetItemIdAndHash>of();
        });

        assertThatThrownBy(() -> DatasetVersionServiceImpl.calculateDeltaDiff(List.of(), source, 10, retry,
                Duration.ofSeconds(60)))
                .hasMessage("Expected 10 rows but only 0 were visible");
        assertThat(reads).hasValue(3);
    }

    @Test
    void passesThroughOtherReadFailures() {
        var failure = new IllegalStateException("query failed");
        var reads = new AtomicInteger();
        Mono<List<DatasetItemIdAndHash>> source = Mono.defer(() -> {
            reads.incrementAndGet();
            return Mono.error(failure);
        });

        assertThatThrownBy(() -> DatasetVersionServiceImpl.calculateDeltaDiff(List.of(), source, 10, retry,
                Duration.ofSeconds(60)))
                .isSameAs(failure);
        assertThat(reads).hasValue(1);
    }

    @Test
    void emptyFirstReadDoesNotSpendTheRetryBudget() {
        var source = Mono.just(List.<DatasetItemIdAndHash>of()).delayElement(Duration.ofMillis(600));

        var stats = DatasetVersionServiceImpl.calculateDeltaDiff(List.of(), source, 0, retry, Duration.ofSeconds(1));

        assertThat(stats).isEqualTo(new DatasetVersionDiffStats(0, 0, 0, 0));
    }

    @Test
    void completeFirstReadDoesNotSpendTheRetryBudget() {
        var rows = List.of(new DatasetItemIdAndHash(UUID.randomUUID(), 1, Set.of(), 0, 0, 0));
        var source = Mono.just(rows).delayElement(Duration.ofMillis(600));

        var stats = DatasetVersionServiceImpl.calculateDeltaDiff(rows, source, 1, retry, Duration.ofSeconds(1));

        assertThat(stats).isEqualTo(new DatasetVersionDiffStats(0, 0, 0, 1));
    }

    @Test
    void stopsWaitingBeforeTheLeaseExpires() {
        var slow = new IncompleteRowsRetryPolicy(3, Duration.ofSeconds(5), Duration.ofSeconds(5));
        var reads = new AtomicInteger();
        var source = Mono.fromSupplier(() -> {
            reads.incrementAndGet();
            return List.<DatasetItemIdAndHash>of();
        });

        assertThatThrownBy(() -> DatasetVersionServiceImpl.calculateDeltaDiff(
                List.of(), source, 10, slow, Duration.ofSeconds(1)))
                .hasRootCauseInstanceOf(java.util.concurrent.TimeoutException.class);
        assertThat(reads).hasValue(1);
    }
}
