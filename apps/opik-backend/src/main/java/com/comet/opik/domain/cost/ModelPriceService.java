package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceCatalog;
import com.comet.opik.api.modelprice.CustomModelPriceResolution;
import com.comet.opik.api.modelprice.CustomModelPriceResolveRequest;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.infrastructure.FeatureFlags;
import com.comet.opik.infrastructure.ModelPricesConfig;
import com.comet.opik.infrastructure.auth.OrganizationResolver;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.cache.CachePut;
import com.comet.opik.infrastructure.cache.Cacheable;
import com.comet.opik.infrastructure.metrics.ErrorMetricsResolver;
import com.comet.opik.utils.Offload;
import com.google.inject.ImplementedBy;
import com.google.inject.Singleton;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import jakarta.inject.Inject;
import lombok.Builder;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.jdbi.v3.core.statement.SqlStatements;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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

    Mono<CustomModelPriceCatalog> findCatalog(String organizationId);

    /**
     * The price layers the current workspace's spans are priced with: its organization's rows, or built-in only.
     * Never fails: an organization lookup that failed, or prices that can't be loaded in time, give
     * {@link PriceLayers#LOAD_FAILED}.
     */
    Mono<PriceLayers> layersFor();

    /**
     * Prices the request with the layers {@link #layersFor()} would give, or with the organization's rows at the
     * request's list version, but errors when the organization lookup or its prices fail, rather than answering with
     * built-in prices as if the organization had no rows.
     */
    Mono<CustomModelPriceResolution> resolve(CustomModelPriceResolveRequest request);

    /** {@link #resolve} for several spans, priced with one load of the layers per list version. */
    Mono<List<CustomModelPriceResolution>> resolveAll(List<CustomModelPriceResolveRequest> requests);

    boolean isCustomRatesEnabled(String organizationId);
}

@Singleton
@Slf4j
class ModelPriceServiceImpl implements ModelPriceService {

    private static final LongCounter LOAD_FAILURES = GlobalOpenTelemetry.get().getMeter(PriceLookupMetrics.METER)
            .counterBuilder("opik.cost.model_prices.load_failures_total")
            .setDescription("""
                    Model price lookups (span writes and LLM-as-judge spend limits) that used built-in prices \
                    because the organization, or its prices, failed to load""")
            .build();

    // Past every list's version, so it prices with the current list.
    private static final long CURRENT_LIST = Long.MAX_VALUE;

    private final TransactionTemplate transactionTemplate;
    private final OrganizationResolver organizationResolver;
    private final FeatureFlags featureFlags;
    private final ModelPriceStore store;
    private final Duration loadTimeout;
    private final int loadQueryTimeoutSeconds;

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
        this.loadQueryTimeoutSeconds = queryTimeoutSeconds(loadTimeout);
        PriceLookupMetrics.publishGauges(GlobalOpenTelemetry.get().getMeter(PriceLookupMetrics.METER),
                featureFlags::isModelPricesEnabled);
    }

    // JDBC takes whole seconds and reads 0 as no timeout, so a load timeout under a second rounds up to one
    static int queryTimeoutSeconds(Duration loadTimeout) {
        return Math.toIntExact(Math.max(1, Math.ceilDiv(loadTimeout.toMillis(), 1000)));
    }

    // The key's version changed when the cached list gained fields and custom rates, so a node running the previous
    // release never reads a list it can't deserialize, and this one never reads a list without them.
    // Returning a value even for an organization with no rows matters: the cache never stores an empty Mono, and most
    // organizations have no rows, so every batch would otherwise read MySQL.
    @Override
    @Cacheable(name = CACHE_NAME, key = "'organization-v2-' + $organizationId", returnType = ModelPriceList.class)
    public Mono<ModelPriceList> findOrganizationList(@NonNull String organizationId) {
        return Offload.blocking(() -> transactionTemplate.inTransaction(READ_ONLY, handle -> {
            // A caller that times out only stops waiting, so without this a slow query would keep its connection
            handle.configure(SqlStatements.class, statements -> statements.setQueryTimeout(loadQueryTimeoutSeconds));
            return store.load(handle, organizationId);
        }));
    }

    // A list version never changes once saved, so its rebuild can be cached as long as the current list.
    @Cacheable(name = CACHE_NAME, key = "'organization-v2-at-' + $listVersion + '-' + $organizationId", returnType = ModelPriceList.class)
    Mono<ModelPriceList> findOrganizationListAt(@NonNull String organizationId, long listVersion) {
        return Offload.blocking(() -> transactionTemplate.inTransaction(READ_ONLY, handle -> {
            handle.configure(SqlStatements.class, statements -> statements.setQueryTimeout(loadQueryTimeoutSeconds));
            return store.loadAt(handle, organizationId, listVersion);
        }));
    }

    @Override
    public Mono<ModelPriceReplaceResult> replaceAll(@NonNull String organizationId,
            @NonNull ModelPriceReplaceRequest request,
            @NonNull String userName) {
        return Offload.blocking(() -> {
            var validation = validate(organizationId, request);
            var saved = transactionTemplate.inTransaction(WRITE, handle -> {
                var result = store.replaceAll(handle, organizationId, request.rows(), validation.rows(),
                        validation.fields(), request.expectedVersion(), userName);
                return SavedList.builder()
                        .result(withWarnings(result, validation, request))
                        .list(store.load(handle, organizationId))
                        .build();
            });
            var result = saved.result();
            if (result.saved()) {
                log.info("Replaced model prices, organization '{}', version '{}'", organizationId, result.version());
            } else {
                log.info("Model prices unchanged, organization '{}', version '{}'", organizationId, result.version());
            }
            return saved;
        }).flatMap(saved -> cacheList(organizationId, saved.list()).thenReturn(saved.result()));
    }

    @Builder(toBuilder = true)
    private record SavedList(@NonNull ModelPriceReplaceResult result, @NonNull ModelPriceList list) {
    }

    // @CachePut writes the saved list rather than evicting it, so the organization's next span batches don't all miss
    // the cache at once and each read MySQL. Not private, or Guice can't intercept it and nothing is written. A Mono,
    // so the write happens before the response goes out. A read that loaded the old list before this save committed
    // can still overwrite it, until the model_prices TTL ends it.
    @CachePut(name = CACHE_NAME, key = "'organization-v2-' + $organizationId")
    Mono<ModelPriceList> cacheList(String organizationId, ModelPriceList list) {
        return Mono.just(list);
    }

    @Override
    public Mono<ModelPriceReplaceResult> previewReplaceAll(@NonNull String organizationId,
            @NonNull ModelPriceReplaceRequest request) {
        return Offload.blocking(() -> {
            var validation = validate(organizationId, request);
            return withWarnings(transactionTemplate.inTransaction(READ_ONLY, handle -> store.previewReplaceAll(handle,
                    organizationId, request.rows(), validation.rows(), validation.fields(), request.expectedVersion())),
                    validation, request);
        });
    }

    @Override
    public Mono<ModelPriceRows> findRows(@NonNull String organizationId) {
        return Offload.blocking(() -> transactionTemplate.inTransaction(READ_ONLY,
                handle -> store.findRows(handle, organizationId)));
    }

    @Override
    public Mono<ModelPriceHistoryPage> findHistory(@NonNull String organizationId, int page, int size) {
        return Offload.blocking(() -> transactionTemplate.inTransaction(READ_ONLY,
                handle -> store.findHistory(handle, organizationId, page, size)));
    }

    @Override
    public Mono<CustomModelPriceCatalog> findCatalog(@NonNull String organizationId) {
        return findRows(organizationId)
                .flatMap(rows -> Offload.cpu(() -> ModelPriceCatalog.of(organizationId, rows,
                        featureFlags.isCustomRatesEnabled(organizationId))));
    }

    @Override
    public Mono<PriceLayers> layersFor() {
        return loadLayers()
                .timeout(loadTimeout)
                .onErrorResume(error -> Mono.deferContextual(ctx -> builtInAfterLoadFailure(error, ctx)));
    }

    private Mono<PriceLayers> loadLayers() {
        return loadLayers(CURRENT_LIST);
    }

    private Mono<PriceLayers> loadLayers(long listVersion) {
        if (!featureFlags.isModelPricesEnabled()) {
            return Mono.just(PriceLayers.BUILT_IN_ONLY);
        }
        return organizationResolver.organizationIdOrError()
                .flatMap(organizationId -> findOrganizationList(organizationId)
                        .flatMap(list -> listVersion >= list.version()
                                ? Mono.just(list)
                                : findOrganizationListAt(organizationId, listVersion))
                        .map(list -> list.toLayers(featureFlags.isCustomRatesEnabled(organizationId))))
                .defaultIfEmpty(PriceLayers.NO_ORGANIZATION);
    }

    // Spans are never refused for prices: a failed load prices them with built-in prices and stamps them as such.
    private Mono<PriceLayers> builtInAfterLoadFailure(Throwable error, ContextView ctx) {
        LOAD_FAILURES.add(1, loadFailureAttributes(error, ctx));
        log.warn("Failed to load model prices, pricing with built-in prices", error);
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
        return loadLayers(listVersionOf(request)).map(layers -> ModelPriceExplainer.explain(request, layers));
    }

    @Override
    public Mono<List<CustomModelPriceResolution>> resolveAll(@NonNull List<CustomModelPriceResolveRequest> requests) {
        Map<Long, Mono<PriceLayers>> layersByVersion = requests.stream()
                .map(ModelPriceServiceImpl::listVersionOf)
                .distinct()
                .collect(Collectors.toMap(Function.identity(), version -> loadLayers(version).cache()));
        return Flux.fromIterable(requests)
                .concatMap(request -> layersByVersion.get(listVersionOf(request))
                        .map(layers -> ModelPriceExplainer.explain(request, layers)))
                .collectList();
    }

    private static long listVersionOf(CustomModelPriceResolveRequest request) {
        return Objects.requireNonNullElse(request.listVersion(), CURRENT_LIST);
    }

    @Override
    public boolean isCustomRatesEnabled(@NonNull String organizationId) {
        return featureFlags.isCustomRatesEnabled(organizationId);
    }

    private static ModelPriceReplaceResult withWarnings(ModelPriceReplaceResult result,
            CustomModelPriceValidator.Result validation, ModelPriceReplaceRequest request) {
        var savedPriceWarnings = CustomModelPriceValidator.savedPriceWarnings(request.rows(), validation.rows(),
                result.diff().updated());
        return result.toBuilder()
                .warnings(Stream.concat(validation.warnings().stream(), savedPriceWarnings.stream()).toList())
                .build();
    }

    private CustomModelPriceValidator.Result validate(String organizationId, ModelPriceReplaceRequest request) {
        var validation = CustomModelPriceValidator.validate(request.rows(), request.fields(),
                featureFlags.isCustomRatesEnabled(organizationId));
        if (!validation.isValid()) {
            throw new ModelPriceValidationException(validation);
        }
        return validation;
    }
}
