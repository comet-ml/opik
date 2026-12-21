package com.comet.opik.domain;

import com.comet.opik.domain.cost.CostService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SpanPricingMetadataTest {

    @Test
    void theBatchPricingReadExtractsEveryMetadataKeyPricingReads() {
        assertThat(SpanDAO.PRICING_METADATA_COLUMNS).containsOnlyKeys(CostService.PRICING_METADATA_KEYS);
        SpanDAO.PRICING_METADATA_COLUMNS.forEach((key, column) -> assertThat(SpanDAO.SELECT_PRICING_INPUTS_BY_IDS)
                .contains("JSONExtractRaw(metadata, '%s') AS %s".formatted(key, column)));
    }
}
