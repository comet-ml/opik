package com.comet.opik.domain.cost;

import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.StringUtils;

import javax.annotation.Nullable;

import java.util.Map;

/**
 * The {@code total_estimated_cost_version} a span gets for a cost Opik computed. A blank version means the client
 * sent the cost, which is why an Opik-computed cost of 0 stays blank unless the version carries something to find.
 * The column is {@code LowCardinality}, so the version names a price list, never a row.
 */
@UtilityClass
public class CostVersion {

    // ESTIMATED COST CHANGE
    // 1.1 - Added cached tokens for OpenAI
    public static final String ESTIMATED = "1.1";

    static final String ORGANIZATION_PREFIX = ";o";
    static final String BUILT_IN_PREFIX = ";b";
    static final String LOAD_FAILED_SUFFIX = ";fb";

    /**
     * {@code 1.1;o<list version>} when the organization's rows set the cost, {@code 1.1;b<price files>} for built-in
     * prices after the organization's prices were looked up, {@code 1.1;fb} when the organization's prices couldn't
     * be loaded for a span with usage, even at 0, as those are the spans to find later. Only a span with a positive
     * token count can be priced by the organization's rows, so a span without one keeps its version when the load
     * fails, and a cost from {@code metadata.cost} keeps plain {@code 1.1}. With custom model prices switched off, or
     * nothing looked up, a built-in cost keeps plain {@code 1.1} too.
     */
    public static String of(@NonNull PricedCost priced, @NonNull PriceLayers layers,
            @Nullable Map<String, Integer> usage) {
        if (priced.source() == CostSource.ORGANIZATION) {
            return ESTIMATED + ORGANIZATION_PREFIX + layers.getListVersion();
        }
        if (layers.getOrigin() == PriceLayers.Origin.LOAD_FAILED && CostService.hasUsage(usage)) {
            return ESTIMATED + LOAD_FAILED_SUFFIX;
        }
        if (priced.cost().signum() <= 0) {
            return "";
        }
        if (priced.source() == CostSource.BUILT_IN
                && (layers.getOrigin() == PriceLayers.Origin.ORGANIZATION
                        || layers.getOrigin() == PriceLayers.Origin.NO_ORGANIZATION)) {
            return ESTIMATED + BUILT_IN_PREFIX + ModelPriceTable.pricesFingerprint();
        }
        return ESTIMATED;
    }

    public static boolean isOrganizationPriced(@Nullable String version) {
        return StringUtils.contains(version, ORGANIZATION_PREFIX);
    }

    public static boolean isLoadFailed(@Nullable String version) {
        return StringUtils.endsWith(version, LOAD_FAILED_SUFFIX);
    }
}
