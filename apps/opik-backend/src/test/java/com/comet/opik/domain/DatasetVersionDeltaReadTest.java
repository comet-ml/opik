package com.comet.opik.domain;

import com.comet.opik.infrastructure.DatasetVersioningConfig;
import io.dropwizard.util.Duration;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatasetVersionDeltaReadTest {
    private final DatasetVersioningConfig.ZeroRowsRetry retry = new DatasetVersioningConfig.ZeroRowsRetry(2,
            Duration.milliseconds(1), Duration.milliseconds(2));

    @Test
    void waitsForCopiedRowsAfterTheEditedRowBecomesVisible() {
        var rows = IntStream.range(0, 10)
                .mapToObj(i -> DatasetItemIdAndHash.builder().itemId(UUID.randomUUID()).build())
                .toList();
        var previous = new ArrayList<>(rows);
        previous.set(0, rows.getFirst().toBuilder().dataHash(1).build());
        var reads = new AtomicInteger();
        var source = Mono.fromSupplier(() -> reads.incrementAndGet() == 1 ? rows.subList(0, 1) : rows);

        var stats = DatasetVersionServiceImpl.calculateDeltaDiff(previous, source, 10, retry);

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
        var stats = DatasetVersionServiceImpl.calculateDeltaDiff(previous, source, 0, retry);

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

        assertThatThrownBy(() -> DatasetVersionServiceImpl.calculateDeltaDiff(List.of(), source, 10, retry))
                .hasMessage("Expected 10 dataset items but only 0 were visible");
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

        assertThatThrownBy(() -> DatasetVersionServiceImpl.calculateDeltaDiff(List.of(), source, 10, retry))
                .isSameAs(failure);
        assertThat(reads).hasValue(1);
    }
}
