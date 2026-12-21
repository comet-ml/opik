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
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Map;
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

    private final CacheManager cacheManager = mock(CacheManager.class);
    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final Duration ttl = Duration.ofSeconds(RandomUtils.secure().randomInt(1, 3_600));
    private final String id = RandomStringUtils.secure().nextAlphanumeric(32);
    private final CachedLookupItem cached = new CachedLookupItem(id, RandomStringUtils.secure().nextAlphanumeric(32));
    private final CachedLookups lookups = Guice.createInjector(new AbstractModule() {
        @Override
        protected void configure() {
            var config = new CacheConfiguration();
            config.setEnabled(true);
            config.setDefaultDuration(ttl);
            var meter = SdkMeterProvider.builder().registerMetricReader(reader).build().get("opik.cache");
            bindInterceptor(Matchers.any(), Matchers.annotatedWith(Cacheable.class),
                    new CacheInterceptor(() -> cacheManager, config, meter));
        }
    }).getInstance(CachedLookups.class);

    @Test
    void findCountsAHitWhenTheCacheHoldsTheValue() {
        when(cacheManager.get(keyOf("reactive_items"), CachedLookupItem.class)).thenReturn(Mono.just(cached));

        var actual = lookups.find(id).block();

        assertThat(actual).isEqualTo(cached);
        assertThat(lookups.loads).hasValue(0);
        assertThat(lookupCounts()).isEqualTo(Map.of(attributes("reactive_items", "hit"), 1L));
    }

    @Test
    void findCountsAMissWhenTheCacheHasNoValue() {
        var key = keyOf("reactive_items");
        when(cacheManager.get(key, CachedLookupItem.class)).thenReturn(Mono.empty());
        when(cacheManager.put(key, CachedLookups.loaded(id), ttl)).thenReturn(Mono.just(true));

        var actual = lookups.find(id).block();

        assertThat(actual).isEqualTo(CachedLookups.loaded(id));
        assertThat(lookups.loads).hasValue(1);
        assertThat(lookupCounts()).isEqualTo(Map.of(attributes("reactive_items", "miss"), 1L));
    }

    @Test
    void findCountsAnErrorAndNoMissWhenTheCacheCannotBeRead() {
        var key = keyOf("reactive_items");
        when(cacheManager.get(key, CachedLookupItem.class))
                .thenReturn(Mono.error(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(32))));
        when(cacheManager.put(key, CachedLookups.loaded(id), ttl)).thenReturn(Mono.just(true));

        var actual = lookups.find(id).block();

        assertThat(actual).isEqualTo(CachedLookups.loaded(id));
        assertThat(lookups.loads).hasValue(1);
        assertThat(lookupCounts()).isEqualTo(Map.of(attributes("reactive_items", "error"), 1L));
    }

    @Test
    void findSyncCountsHitsMissesAndErrors() {
        var key = keyOf("sync_items");
        when(cacheManager.getSync(key, CachedLookupItem.class))
                .thenReturn(cached)
                .thenReturn(null)
                .thenThrow(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(32)));

        var actual = List.of(lookups.findSync(id), lookups.findSync(id), lookups.findSync(id));

        assertThat(actual).isEqualTo(List.of(cached, CachedLookups.loaded(id), CachedLookups.loaded(id)));
        assertThat(lookupCounts()).isEqualTo(Map.of(
                attributes("sync_items", "hit"), 1L,
                attributes("sync_items", "miss"), 1L,
                attributes("sync_items", "error"), 1L));
    }

    @Test
    void findAllCountsAHitWhenTheCacheHoldsTheList() {
        doReturn(Mono.just(List.of(cached))).when(cacheManager).get(eq(keyOf("listed_items")),
                any(TypeReference.class));

        var actual = lookups.findAll(id).collectList().block();

        assertThat(actual).isEqualTo(List.of(cached));
        assertThat(lookups.loads).hasValue(0);
        assertThat(lookupCounts()).isEqualTo(Map.of(attributes("listed_items", "hit"), 1L));
    }

    @Test
    void findAllCountsAMissWhenTheCacheHoldsAnEmptyList() {
        var key = keyOf("listed_items");
        doReturn(Mono.just(List.of())).when(cacheManager).get(eq(key), any(TypeReference.class));
        when(cacheManager.put(key, List.of(CachedLookups.loaded(id)), ttl)).thenReturn(Mono.just(true));

        var actual = lookups.findAll(id).collectList().block();

        assertThat(actual).isEqualTo(List.of(CachedLookups.loaded(id)));
        assertThat(lookups.loads).hasValue(1);
        assertThat(lookupCounts()).isEqualTo(Map.of(attributes("listed_items", "miss"), 1L));
    }

    private String keyOf(String cache) {
        return "%s:-%s".formatted(cache, id);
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
