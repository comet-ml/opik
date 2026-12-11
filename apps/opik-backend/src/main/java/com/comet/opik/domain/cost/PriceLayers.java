package com.comet.opik.domain.cost;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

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

    private PriceLayers(Origin origin, @Nullable String organizationId, long listVersion,
            List<CustomModelPrice> rows, List<ModelPriceField> fields) {
        this.origin = origin;
        this.organizationId = organizationId;
        this.listVersion = listVersion;
        this.rowsByKey = rows.stream()
                .collect(Collectors.toUnmodifiableMap(row -> RowKey.of(row.modelName(), row.provider()),
                        Function.identity(), (first, duplicate) -> first));
        this.fieldsByKey = fields.stream()
                .collect(Collectors.toUnmodifiableMap(ModelPriceField::fieldKey, Function.identity(),
                        (first, duplicate) -> first));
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

    private record RowKey(String modelName, String provider) {
        static RowKey of(String modelName, String provider) {
            return new RowKey(modelName.toLowerCase(Locale.ROOT), provider.toLowerCase(Locale.ROOT));
        }
    }
}
