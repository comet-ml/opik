package com.comet.opik.infrastructure.cache;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicInteger;

class CachedLookups {

    final AtomicInteger loads = new AtomicInteger();

    @Cacheable(name = "reactive_items", key = "$id", returnType = CachedLookupItem.class)
    public Mono<CachedLookupItem> find(String id) {
        loads.incrementAndGet();
        return Mono.just(loaded(id));
    }

    @Cacheable(name = "sync_items", key = "$id", returnType = CachedLookupItem.class)
    public CachedLookupItem findSync(String id) {
        loads.incrementAndGet();
        return loaded(id);
    }

    @Cacheable(name = "listed_items", key = "$id", returnType = CachedLookupItem.class)
    public Flux<CachedLookupItem> findAll(String id) {
        loads.incrementAndGet();
        return Flux.just(loaded(id));
    }

    static CachedLookupItem loaded(String id) {
        return new CachedLookupItem(id, "loaded-%s".formatted(id));
    }
}
