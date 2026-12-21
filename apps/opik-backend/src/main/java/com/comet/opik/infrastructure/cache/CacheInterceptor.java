package com.comet.opik.infrastructure.cache;

import com.comet.opik.infrastructure.CacheConfiguration;
import com.comet.opik.utils.TypeReferenceUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.type.TypeFactory;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import io.vavr.CheckedFunction2;
import jakarta.inject.Provider;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.mvel2.MVEL;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.Serializable;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

@Slf4j
public class CacheInterceptor implements MethodInterceptor {

    static final String LOOKUPS = "opik.cache.lookups";
    static final AttributeKey<String> CACHE = AttributeKey.stringKey("cache");
    static final AttributeKey<String> RESULT = AttributeKey.stringKey("result");

    private enum Result {
        HIT,
        MISS,
        ERROR
    }

    private final @NonNull Provider<CacheManager> cacheManager;
    private final @NonNull CacheConfiguration cacheConfiguration;
    private final @NonNull LongCounter lookups;
    private final Map<String, Map<Result, Attributes>> lookupAttributes = new ConcurrentHashMap<>();
    /** Each key expression compiled once: interpreting it again on every cached call costs CPU on hot paths. */
    private final Map<String, Serializable> compiledKeys = new ConcurrentHashMap<>();

    public CacheInterceptor(@NonNull Provider<CacheManager> cacheManager,
            @NonNull CacheConfiguration cacheConfiguration, @NonNull Meter meter) {
        this.cacheManager = cacheManager;
        this.cacheConfiguration = cacheConfiguration;
        this.lookups = meter.counterBuilder(LOOKUPS)
                .setDescription("""
                        @Cacheable reads by cache name and result: hit, miss (the method ran) or error (the cache \
                        could not be read, so the method ran)""")
                .build();
    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Method method = invocation.getMethod();

        if (!cacheConfiguration.isEnabled()) {
            return invocation.proceed();
        }

        boolean isReactive = Stream.of(Mono.class, Flux.class)
                .anyMatch(clazz -> clazz.isAssignableFrom(method.getReturnType()));

        var cacheable = method.getAnnotation(Cacheable.class);
        if (cacheable != null) {
            return runCacheAwareAction(invocation, cacheable.name(), cacheable.key(),
                    (key, group) -> processCacheableMethod(invocation, isReactive, key, group, cacheable));
        }

        var cachePut = method.getAnnotation(CachePut.class);
        if (cachePut != null) {
            return runCacheAwareAction(invocation, cachePut.name(), cachePut.key(),
                    (key, group) -> processCachePutMethod(invocation, isReactive, key, group));
        }

        var cacheEvict = method.getAnnotation(CacheEvict.class);
        if (cacheEvict != null) {
            return runCacheAwareAction(invocation, cacheEvict.name(), cacheEvict.key(),
                    (key, group) -> processCacheEvictMethod(invocation, isReactive, key, cacheEvict));
        }

        return invocation.proceed();
    }

    private Object runCacheAwareAction(
            MethodInvocation invocation, String group, String keyArgs, CheckedFunction2<String, String, Object> action)
            throws Throwable {
        String key;
        try {
            key = getKeyName(group, keyArgs, invocation);
        } catch (Exception e) {
            // If there is an error evaluating the key, proceed without caching
            log.warn("Cache will be skipped due to error evaluating key expression '{}'", keyArgs, e);
            return invocation.proceed();
        }
        return action.apply(key, group);
    }

    private Object processCacheEvictMethod(
            MethodInvocation invocation, boolean isReactive, String key, CacheEvict cacheEvict) throws Throwable {
        if (isReactive) {
            try {
                return ((Mono<?>) invocation.proceed())
                        .flatMap(value -> cacheManager.get().evict(key, cacheEvict.keyUsesPatternMatching())
                                .thenReturn(value)
                                .onErrorResume(exception -> {
                                    log.error("Error evicting cache", exception);
                                    return Mono.just(value); // Return value even if evict fails
                                }))
                        .switchIfEmpty(
                                cacheManager.get().evict(key, cacheEvict.keyUsesPatternMatching())
                                        .onErrorResume(exception -> {
                                            log.error("Error evicting cache", exception);
                                            return Mono.empty();
                                        })
                                        .then(Mono.empty()))
                        .map(Function.identity());
            } catch (Throwable e) {
                return Mono.error(e);
            }
        } else {
            var value = invocation.proceed();
            try {
                // Evict cache asynchronously to avoid blocking the execution thread. Makes cache eventual consistent
                cacheManager.get().evictAsync(key, cacheEvict.keyUsesPatternMatching());
            } catch (RuntimeException exception) {
                log.error("Error evicting async cache", exception);
            }
            return value;
        }
    }

    private Object processCachePutMethod(
            MethodInvocation invocation, boolean isReactive, String key, String group) throws Throwable {
        if (isReactive) {
            try {
                return ((Mono<?>) invocation.proceed()).flatMap(value -> cachePut(value, key, group));
            } catch (Throwable e) {
                return Mono.error(e);
            }
        } else {
            return processSyncCacheMiss(invocation, key, group);
        }
    }

    private Object processCacheableMethod(
            MethodInvocation invocation, boolean isReactive, String key, String group, Cacheable cacheable)
            throws Throwable {
        if (isReactive) {
            if (invocation.getMethod().getReturnType().isAssignableFrom(Mono.class)) {
                return handleMono(invocation, key, group, cacheable);
            } else {
                return handleFlux(invocation, key, group, cacheable);
            }
        } else {
            Object cachedValue;
            try {
                if (cacheable.wrapperType() != Object.class) {
                    var typeReference = TypeReferenceUtils.forTypes(
                            cacheable.wrapperType(), cacheable.returnType());
                    cachedValue = cacheManager.get().getSync(key, typeReference);
                } else {
                    cachedValue = cacheManager.get().getSync(key, invocation.getMethod().getReturnType());
                }
            } catch (RuntimeException exception) {
                log.error("Error getting value synchronously from cache", exception);
                countLookup(group, Result.ERROR);
                return processSyncCacheMiss(invocation, key, group);
            }
            countLookup(group, cachedValue != null ? Result.HIT : Result.MISS);
            if (cachedValue != null) {
                return cachedValue;
            }
            return processSyncCacheMiss(invocation, key, group);
        }
    }

    private Flux<Object> handleFlux(MethodInvocation invocation, String key, String group, Cacheable cacheable) {
        if (cacheable.wrapperType() != Object.class) {
            TypeReference typeReference = TypeReferenceUtils.forTypes(cacheable.wrapperType(),
                    cacheable.returnType());

            TypeReference<List<?>> collectionType = new TypeReference<>() {
                @Override
                public Type getType() {
                    return TypeFactory.defaultInstance().constructCollectionType(List.class,
                            (JavaType) typeReference.getType());
                }
            };

            return getFromCacheOrCallMethod(invocation, key, group, collectionType);
        }

        TypeReference<List<?>> collectionType = new TypeReference<>() {
            @Override
            public Type getType() {
                return TypeFactory.defaultInstance().constructCollectionType(List.class, cacheable.returnType());
            }
        };

        return getFromCacheOrCallMethod(invocation, key, group, collectionType);
    }

    private Flux<Object> getFromCacheOrCallMethod(MethodInvocation invocation, String key, String group,
            TypeReference<List<?>> collectionType) {
        return counted(cacheManager.get().get(key, collectionType), group, list -> !list.isEmpty())
                .map(Collection.class::cast)
                .flatMapMany(Flux::fromIterable)
                .switchIfEmpty(processFluxCacheMiss(invocation, key, group));
    }

    private Mono<Object> handleMono(MethodInvocation invocation, String key, String group, Cacheable cacheable) {
        if (cacheable.wrapperType() != Object.class) {
            TypeReference typeReference = TypeReferenceUtils.forTypes(cacheable.wrapperType(),
                    cacheable.returnType());

            return counted(cacheManager.get().get(key, typeReference), group)
                    .switchIfEmpty(processCacheMiss(invocation, key, group));
        }

        return counted(cacheManager.get().get(key, cacheable.returnType()), group)
                .map(Object.class::cast)
                .switchIfEmpty(processCacheMiss(invocation, key, group));
    }

    private <T> Mono<T> counted(Mono<T> cacheRead, String group) {
        return counted(cacheRead, group, value -> true);
    }

    // A read that fails is treated as a miss, so the method runs, but it's counted apart: those are cache outages. A
    // cached empty list is a miss too, as the empty Flux it makes runs the method all the same.
    private <T> Mono<T> counted(Mono<T> cacheRead, String group, Predicate<T> answersTheCall) {
        return cacheRead
                .doOnSuccess(value -> countLookup(group,
                        value != null && answersTheCall.test(value) ? Result.HIT : Result.MISS))
                .onErrorResume(exception -> {
                    log.error("Error getting value from cache", exception);
                    countLookup(group, Result.ERROR);
                    return Mono.empty();
                });
    }

    private void countLookup(String group, Result result) {
        lookups.add(1, lookupAttributes.computeIfAbsent(group, CacheInterceptor::attributesOf).get(result));
    }

    private static Map<Result, Attributes> attributesOf(String group) {
        var attributes = new EnumMap<Result, Attributes>(Result.class);
        for (Result result : Result.values()) {
            attributes.put(result, Attributes.of(CACHE, group, RESULT, result.name().toLowerCase(Locale.ROOT)));
        }
        return attributes;
    }

    private Object processSyncCacheMiss(MethodInvocation invocation, String key, String group) throws Throwable {
        var value = invocation.proceed();
        cachePutAsync(value, key, group);
        return value;
    }

    private Mono<Object> processCacheMiss(MethodInvocation invocation, String key, String group) {
        return Mono.defer(() -> {
            try {
                return ((Mono<?>) invocation.proceed())
                        .flatMap(value -> cachePut(value, key, group));
            } catch (Throwable e) {
                return Mono.error(e);
            }
        });
    }

    private Flux<Object> processFluxCacheMiss(MethodInvocation invocation, String key, String group) {
        return Flux.defer(() -> {
            try {
                Flux<Object> flux = (Flux<Object>) invocation.proceed();

                var cacheable = flux.cache()
                        .collectList()
                        .flatMap(value -> cachePut(value, key, group));

                return flux
                        .doOnSubscribe(subscription -> Schedulers.boundedElastic().schedule(() -> cacheable.subscribe(
                                __ -> log.debug("Flux value put in cache"),
                                e -> log.error("Error putting flux value in cache", e))));
            } catch (Throwable e) {
                return Flux.error(e);
            }
        });
    }

    private Mono<Object> cachePut(Object value, String key, String group) {
        Duration ttlDuration = cacheConfiguration.getCaches().getOrDefault(group,
                cacheConfiguration.getDefaultDuration());
        return cacheManager.get().put(key, value, ttlDuration)
                .thenReturn(value)
                .onErrorResume(e -> {
                    log.error("Error putting value in cache", e);
                    return Mono.just(value);
                });
    }

    private void cachePutAsync(Object value, String key, String group) {
        // Methods returning null values are not cached
        if (value == null) {
            return;
        }
        try {
            var ttlDuration = cacheConfiguration.getCaches()
                    .getOrDefault(group, cacheConfiguration.getDefaultDuration());
            // Set cache asynchronously to avoid blocking the execution thread. Makes cache eventual consistent
            cacheManager.get().putAsync(key, value, ttlDuration);
        } catch (RuntimeException exception) {
            log.error("Error putting async value in cache", exception);
        }
    }

    private String getKeyName(String name, String key, MethodInvocation invocation) {
        Map<String, Object> params = new HashMap<>();

        // Use Parameter to resolve parameter names
        Parameter[] parameters = invocation.getMethod().getParameters();
        Object[] args = invocation.getArguments();

        // Populate the context map with parameter names and values
        for (int i = 0; i < invocation.getMethod().getParameterCount(); i++) {
            Object value = args[i];
            params.put("$" + parameters[i].getName(), value != null ? value : ""); // Null safety
        }

        var compiledKey = compiledKeys.computeIfAbsent(key, MVEL::compileExpression);
        // String.valueOf, as MVEL.evalToString does, so a null result still fails the "null" check below.
        String evaluatedKey = Objects.requireNonNull(String.valueOf(MVEL.executeExpression(compiledKey, params)),
                "Key expression cannot return be null");
        if (evaluatedKey.isEmpty() || evaluatedKey.equals("null")) {
            throw new IllegalArgumentException("Key expression cannot return an empty string");
        }
        return "%s:-%s".formatted(name, evaluatedKey);
    }
}
