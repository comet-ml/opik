package com.comet.opik.infrastructure.cache;

import com.comet.opik.infrastructure.CacheConfiguration;
import com.fasterxml.jackson.core.type.TypeReference;
import com.google.inject.AbstractModule;
import com.google.inject.Guice;
import com.google.inject.matcher.Matchers;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CacheInterceptorLookupsTest {

    private static final AttributeKey<String> CACHE = AttributeKey.stringKey("cache");
    private static final AttributeKey<String> RESULT = AttributeKey.stringKey("result");

    record Item(String id, String value) {
    }

    static class Lookups {

        private final AtomicInteger loads = new AtomicInteger();

        @Cacheable(name = "reactive_items", key = "$id", returnType = Item.class)
        public Mono<Item> find(String id) {
            loads.incrementAndGet();
            return Mono.just(loaded(id));
        }

        @Cacheable(name = "sync_items", key = "$id", returnType = Item.class)
        public Item findSync(String id) {
            loads.incrementAndGet();
            return loaded(id);
        }

        @Cacheable(name = "listed_items", key = "$id", returnType = Item.class)
        public Flux<Item> findAll(String id) {
            loads.incrementAndGet();
            return Flux.just(loaded(id));
        }

        static Item loaded(String id) {
            return new Item(id, "loaded-" + id);
        }
    }

    private final CacheManager cacheManager = mock(CacheManager.class);
    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final Duration ttl = Duration.ofSeconds(RandomUtils.secure().randomInt(1, 3_600));
    private final String id = RandomStringUtils.secure().nextAlphanumeric(32);
    private final Item cached = new Item(id, RandomStringUtils.secure().nextAlphanumeric(32));
    private final Lookups lookups = Guice.createInjector(new AbstractModule() {
        @Override
        protected void configure() {
            var config = new CacheConfiguration();
            config.setEnabled(true);
            config.setDefaultDuration(ttl);
            var meter = SdkMeterProvider.builder().registerMetricReader(reader).build().get("opik.cache");
            bindInterceptor(Matchers.any(), Matchers.annotatedWith(Cacheable.class),
                    new CacheInterceptor(() -> cacheManager, config, meter));
        }
    }).getInstance(Lookups.class);

    @Test
    void findCountsAHitWhenTheCacheHoldsTheValue() {
        when(cacheManager.get("reactive_items:-" + id, Item.class)).thenReturn(Mono.just(cached));

        var actual = lookups.find(id).block();

        assertThat(actual).isEqualTo(cached);
        assertThat(lookups.loads).hasValue(0);
        assertThat(lookupCounts()).isEqualTo(Map.of(attributes("reactive_items", "hit"), 1L));
    }

    @Test
    void findCountsAMissWhenTheCacheHasNoValue() {
        var key = "reactive_items:-" + id;
        when(cacheManager.get(key, Item.class)).thenReturn(Mono.empty());
        when(cacheManager.put(key, Lookups.loaded(id), ttl)).thenReturn(Mono.just(true));

        var actual = lookups.find(id).block();

        assertThat(actual).isEqualTo(Lookups.loaded(id));
        assertThat(lookups.loads).hasValue(1);
        assertThat(lookupCounts()).isEqualTo(Map.of(attributes("reactive_items", "miss"), 1L));
    }

    @Test
    void findCountsAnErrorAndNoMissWhenTheCacheCannotBeRead() {
        var key = "reactive_items:-" + id;
        when(cacheManager.get(key, Item.class))
                .thenReturn(Mono.error(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(32))));
        when(cacheManager.put(key, Lookups.loaded(id), ttl)).thenReturn(Mono.just(true));

        var actual = lookups.find(id).block();

        assertThat(actual).isEqualTo(Lookups.loaded(id));
        assertThat(lookups.loads).hasValue(1);
        assertThat(lookupCounts()).isEqualTo(Map.of(attributes("reactive_items", "error"), 1L));
    }

    @Test
    void findSyncCountsHitsMissesAndErrors() {
        var key = "sync_items:-" + id;
        when(cacheManager.getSync(key, Item.class))
                .thenReturn(cached)
                .thenReturn(null)
                .thenThrow(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(32)));

        var actual = List.of(lookups.findSync(id), lookups.findSync(id), lookups.findSync(id));

        assertThat(actual).isEqualTo(List.of(cached, Lookups.loaded(id), Lookups.loaded(id)));
        assertThat(lookupCounts()).isEqualTo(Map.of(
                attributes("sync_items", "hit"), 1L,
                attributes("sync_items", "miss"), 1L,
                attributes("sync_items", "error"), 1L));
    }

    @Test
    void findAllCountsAHitWhenTheCacheHoldsTheList() {
        doReturn(Mono.just(List.of(cached))).when(cacheManager).get(eq("listed_items:-" + id),
                any(TypeReference.class));

        var actual = lookups.findAll(id).collectList().block();

        assertThat(actual).isEqualTo(List.of(cached));
        assertThat(lookups.loads).hasValue(0);
        assertThat(lookupCounts()).isEqualTo(Map.of(attributes("listed_items", "hit"), 1L));
    }

    private static Attributes attributes(String cache, String result) {
        return Attributes.of(CACHE, cache, RESULT, result);
    }

    private Map<Attributes, Long> lookupCounts() {
        return reader.collectAllMetrics().stream()
                .filter(data -> data.getName().equals("opik.cache.lookups"))
                .flatMap(data -> data.getLongSumData().getPoints().stream())
                .collect(Collectors.toMap(LongPointData::getAttributes, LongPointData::getValue));
    }
}
