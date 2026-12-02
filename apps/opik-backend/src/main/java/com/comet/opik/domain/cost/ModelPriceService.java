package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceResolution;
import com.comet.opik.api.modelprice.CustomModelPriceResolveRequest;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.infrastructure.FeatureFlags;
import com.comet.opik.infrastructure.ModelPricesConfig;
import com.comet.opik.infrastructure.auth.OrganizationResolver;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.cache.CacheEvict;
import com.comet.opik.infrastructure.cache.Cacheable;
import com.comet.opik.infrastructure.metrics.ErrorMetricsResolver;
import com.google.inject.ImplementedBy;
import com.google.inject.Singleton;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import jakarta.inject.Inject;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.ContextView;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

@ImplementedBy(ModelPriceServiceImpl.class)
public interface ModelPriceService {

    String CACHE_NAME = "model_prices";

    /** The organization's saved rows; an organization with none gets an empty list at version 0. */
    Mono<ModelPriceList> findOrganizationList(String organizationId);

    Mono<ModelPriceReplaceResult> replaceAll(String organizationId, ModelPriceReplaceRequest request, String userName);

    /** What {@link #replaceAll} would change, without writing anything. */
    Mono<ModelPriceReplaceResult> previewReplaceAll(String organizationId, ModelPriceReplaceRequest request);

    Mono<ModelPriceRows> findRows(String organizationId);

    Mono<ModelPriceHistoryPage> findHistory(String organizationId, int page, int size);

    /**
     * The price layers the current workspace's spans are priced with: its organization's rows, or built-in only.
     * Never fails: an organization lookup that failed, or prices that can't be loaded in time, give
     * {@link PriceLayers#LOAD_FAILED}.
     */
    Mono<PriceLayers> layersFor();

    Mono<CustomModelPriceResolution> resolve(CustomModelPriceResolveRequest request);
}

@Singleton
@Slf4j
class ModelPriceServiceImpl implements ModelPriceService {

    private static final Duration LOAD_FAILURE_LOG_INTERVAL = Duration.ofMinutes(1);
    private static final LongCounter LOAD_FAILURES = GlobalOpenTelemetry.get().getMeter("opik.cost")
            .counterBuilder("opik.cost.model_prices.load_failures_total")
            .setDescription("""
                    Model price lookups (span writes and LLM-as-judge spend limits) that used built-in prices \
                    because the organization, or its prices, failed to load""")
            .build();

    private final TransactionTemplate transactionTemplate;
    private final OrganizationResolver organizationResolver;
    private final FeatureFlags featureFlags;
    private final ModelPriceStore store;
    private final Duration loadTimeout;
    private final AtomicLong lastLoadFailureLoggedAt = new AtomicLong();

    @Inject
    ModelPriceServiceImpl(@NonNull TransactionTemplate transactionTemplate, @NonNull IdGenerator idGenerator,
            @NonNull OrganizationResolver organizationResolver,
            @NonNull FeatureFlags featureFlags,
            @NonNull @Config("modelPrices") ModelPricesConfig config) {
        this.transactionTemplate = transactionTemplate;
        this.organizationResolver = organizationResolver;
        this.featureFlags = featureFlags;
        this.store = new ModelPriceStore(idGenerator::generateId);
        this.loadTimeout = config.getLoadTimeout().toJavaDuration();
    }

    // Returning a value even for an organization with no rows matters: the cache never stores an empty Mono, and most
    // organizations have no rows, so every batch would otherwise read MySQL.
    @Override
    @Cacheable(name = CACHE_NAME, key = "'organization-' + $organizationId", returnType = ModelPriceList.class)
    public Mono<ModelPriceList> findOrganizationList(@NonNull String organizationId) {
        return Mono.fromCallable(() -> transactionTemplate.inTransaction(READ_ONLY,
                handle -> store.load(handle, organizationId)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    // A Mono, not a plain value, so the cache interceptor evicts inside the chain, before the response goes out; a
    // plain method evicts later in the background. A read that loaded the old list before this save committed can
    // still cache it after the eviction, and it stays until the model_prices TTL ends it.
    @Override
    @CacheEvict(name = CACHE_NAME, key = "'organization-' + $organizationId")
    public Mono<ModelPriceReplaceResult> replaceAll(@NonNull String organizationId,
            @NonNull ModelPriceReplaceRequest request,
            @NonNull String userName) {
        return Mono.fromCallable(() -> {
            var validation = validate(request);
            var result = transactionTemplate.inTransaction(WRITE, handle -> store.replaceAll(handle, organizationId,
                    validation.rows(), request.expectedVersion(), userName));
            if (result.saved()) {
                log.info("Replaced model prices, organization '{}', version '{}'", organizationId, result.version());
            } else {
                log.info("Model prices unchanged, organization '{}', version '{}'", organizationId, result.version());
            }
            return result.toBuilder().warnings(validation.warnings()).build();
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<ModelPriceReplaceResult> previewReplaceAll(@NonNull String organizationId,
            @NonNull ModelPriceReplaceRequest request) {
        return Mono.fromCallable(() -> {
            var validation = validate(request);
            return transactionTemplate.inTransaction(READ_ONLY, handle -> store.previewReplaceAll(handle,
                    organizationId, validation.rows(), request.expectedVersion()))
                    .toBuilder()
                    .warnings(validation.warnings())
                    .build();
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<ModelPriceRows> findRows(@NonNull String organizationId) {
        return Mono.fromCallable(() -> transactionTemplate.inTransaction(READ_ONLY,
                handle -> store.findRows(handle, organizationId)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<ModelPriceHistoryPage> findHistory(@NonNull String organizationId, int page, int size) {
        return Mono.fromCallable(() -> transactionTemplate.inTransaction(READ_ONLY,
                handle -> store.findHistory(handle, organizationId, page, size)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<PriceLayers> layersFor() {
        if (!featureFlags.isModelPricesEnabled()) {
            return Mono.just(PriceLayers.BUILT_IN_ONLY);
        }
        return organizationResolver.organizationIdOrError()
                .flatMap(organizationId -> findOrganizationList(organizationId).map(ModelPriceList::toLayers))
                .defaultIfEmpty(PriceLayers.NO_ORGANIZATION)
                .timeout(loadTimeout)
                .onErrorResume(error -> Mono.deferContextual(ctx -> builtInAfterLoadFailure(error, ctx)));
    }

    // Spans are never refused for prices: a failed load prices them with built-in prices and stamps them as such.
    // One warning a minute is enough to see it; the counter shows how many lookups it touched, per workspace.
    private Mono<PriceLayers> builtInAfterLoadFailure(Throwable error, ContextView ctx) {
        LOAD_FAILURES.add(1, loadFailureAttributes(error, ctx));
        long now = System.currentTimeMillis();
        long last = lastLoadFailureLoggedAt.get();
        if (now - last >= LOAD_FAILURE_LOG_INTERVAL.toMillis() && lastLoadFailureLoggedAt.compareAndSet(last, now)) {
            log.warn("Failed to load model prices, pricing with built-in prices", error);
        }
        return Mono.just(PriceLayers.LOAD_FAILED);
    }

    static Attributes loadFailureAttributes(Throwable error, ContextView ctx) {
        String workspaceId = StringUtils.defaultIfBlank(ctx.getOrDefault(RequestContext.WORKSPACE_ID, null),
                ErrorMetricsResolver.UNKNOWN);
        return Attributes.of(
                ErrorMetricsResolver.WORKSPACE_ID_KEY, workspaceId,
                ErrorMetricsResolver.WORKSPACE_NAME_KEY,
                StringUtils.defaultIfBlank(ctx.getOrDefault(RequestContext.WORKSPACE_NAME, null), workspaceId),
                ErrorMetricsResolver.ERROR_TYPE_KEY, ErrorMetricsResolver.errorType(error));
    }

    @Override
    public Mono<CustomModelPriceResolution> resolve(@NonNull CustomModelPriceResolveRequest request) {
        return layersFor().map(layers -> ModelPriceExplainer.explain(request, layers));
    }

    private CustomModelPriceValidator.Result validate(ModelPriceReplaceRequest request) {
        var validation = CustomModelPriceValidator.validate(request.rows());
        if (!validation.isValid()) {
            throw new ModelPriceValidationException(validation);
        }
        return validation;
    }
}
