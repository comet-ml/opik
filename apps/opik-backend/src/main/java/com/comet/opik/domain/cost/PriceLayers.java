package com.comet.opik.domain.cost;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;

import javax.annotation.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
public final class PriceLayers {

    /** Built-in prices only, with custom model prices switched off: spans are stamped exactly as before them. */
    public static final PriceLayers BUILT_IN_ONLY = new PriceLayers(Origin.DISABLED, null, 0, List.of(), List.of());

    /** Built-in prices only, because no span in the write has usage to price, so nothing was looked up. */
    public static final PriceLayers NOT_NEEDED = new PriceLayers(Origin.NOT_NEEDED, null, 0, List.of(), List.of());

    /** Built-in prices only, because the workspace's organization is unknown. */
    public static final PriceLayers NO_ORGANIZATION = new PriceLayers(Origin.NO_ORGANIZATION, null, 0, List.of(),
            List.of());

    /** Built-in prices only, because the organization's prices could not be loaded. */
    public static final PriceLayers LOAD_FAILED = new PriceLayers(Origin.LOAD_FAILED, null, 0, List.of(), List.of());

    enum Origin {
        DISABLED,
        NOT_NEEDED,
        NO_ORGANIZATION,
        LOAD_FAILED,
        ORGANIZATION
    }

    @Getter(AccessLevel.PACKAGE)
    private final @NonNull Origin origin;
    @Getter
    private final @Nullable String organizationId;
    @Getter
    private final long listVersion;
    private final Map<RowKey, CustomModelPrice> rowsByKey;
    private final Map<String, ModelPriceField> fieldsByKey;
    private final Map<String, Set<String>> fixedRowProvidersByName;
    private final Set<String> rowProviders;

    private PriceLayers(Origin origin, @Nullable String organizationId, long listVersion,
            List<CustomModelPrice> rows, List<ModelPriceField> fields) {
        this.origin = origin;
        this.organizationId = organizationId;
        this.listVersion = listVersion;
        // A row keeps its model name as typed, while a span is looked up by its name after the first '/'. Its provider
        // is keyed the way span providers are looked up, so a row saved under a name since aliased still matches.
        this.rowsByKey = rows.stream()
                .collect(Collectors.toUnmodifiableMap(
                        row -> RowKey.of(ModelPriceTable.rowModelName(row.modelName()),
                                ProviderRegistry.toLiteLlmName(row.provider())),
                        Function.identity(), this::savedUnderCanonicalProvider));
        this.fieldsByKey = fields.stream()
                .collect(Collectors.toUnmodifiableMap(ModelPriceField::fieldKey, Function.identity(),
                        (first, duplicate) -> first));
        this.fixedRowProvidersByName = rows.stream()
                .filter(row -> row.kind() == CustomModelPrice.Kind.FIXED && !row.provider().isEmpty())
                .collect(Collectors.groupingBy(row -> nameKey(row.modelName()),
                        Collectors.mapping(row -> ProviderRegistry.toLiteLlmName(row.provider()),
                                Collectors.toUnmodifiableSet())));
        this.rowProviders = rows.stream()
                .map(CustomModelPrice::provider)
                .filter(provider -> !provider.isEmpty())
                .map(ProviderRegistry::toLiteLlmName)
                .collect(Collectors.toUnmodifiableSet());
    }

    public static PriceLayers of(@NonNull String organizationId, long listVersion,
            @NonNull List<CustomModelPrice> rows) {
        return of(organizationId, listVersion, rows, List.of());
    }

    public static PriceLayers of(@NonNull String organizationId, long listVersion,
            @NonNull List<CustomModelPrice> rows, @NonNull List<ModelPriceField> fields) {
        return new PriceLayers(Origin.ORGANIZATION, organizationId, listVersion, rows, fields);
    }

    /** The organization's priced field for a usage key, matched exactly, as span usage keys are. */
    @Nullable ModelPriceField field(@NonNull String fieldKey) {
        return fieldsByKey.get(fieldKey);
    }

    boolean hasRows() {
        return !rowsByKey.isEmpty();
    }

    @Nullable CustomModelPrice find(@NonNull String modelName, @NonNull String provider) {
        return rowsByKey.get(RowKey.of(modelName, provider));
    }

    Set<String> rowProviders() {
        return rowProviders;
    }

    /** The providers, canonical, of the fixed rows named {@code modelName} as typed, ignoring case. */
    Set<String> fixedRowProvidersNamed(@NonNull String modelName) {
        return fixedRowProvidersByName.getOrDefault(nameKey(modelName), Set.of());
    }

    /**
     * Two rows for one model whose providers are aliases of each other, such as {@code moonshot_ai} and
     * {@code moonshot}: saving refuses the pair, so only rows saved before the alias existed collide. The row saved under
     * the canonical name wins, whatever the order the rows load in.
     */
    private CustomModelPrice savedUnderCanonicalProvider(CustomModelPrice first, CustomModelPrice second) {
        var kept = isSavedUnderCanonicalName(second) && !isSavedUnderCanonicalName(first) ? second : first;
        log.warn("Aliased custom price rows collide, organizationId '{}', model '{}', kept '{}', dropped '{}'",
                organizationId, first.modelName(), kept.provider(),
                kept == first ? second.provider() : first.provider());
        return kept;
    }

    private static boolean isSavedUnderCanonicalName(CustomModelPrice row) {
        return row.provider().trim().equalsIgnoreCase(ProviderRegistry.toLiteLlmName(row.provider()));
    }

    private static String nameKey(String modelName) {
        return modelName.trim().toLowerCase(Locale.ROOT);
    }

    private record RowKey(String modelName, String provider) {
        static RowKey of(String modelName, String provider) {
            return new RowKey(modelName.toLowerCase(Locale.ROOT), provider.toLowerCase(Locale.ROOT));
        }
    }
}
