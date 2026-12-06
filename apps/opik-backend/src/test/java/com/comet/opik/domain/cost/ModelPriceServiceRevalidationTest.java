package com.comet.opik.domain.cost;

import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.utils.JsonUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ModelPriceServiceRevalidationTest {

    private static final String PROVIDER = "ollama:local";
    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();

    private final String model = "local/" + RandomStringUtils.secure().nextAlphanumeric(10).toLowerCase();
    private final CustomModelPrice saved = CustomModelPrice.builder()
            .modelName(model)
            .provider(PROVIDER)
            .kind(CustomModelPrice.Kind.FIXED)
            .inputPerMillion(new BigDecimal("2"))
            .build();
    private final ModelPriceReplaceRequest request = new ModelPriceReplaceRequest(List.of(JsonUtils.valueToTree(
            Map.of("model", model, "provider", PROVIDER, "kind", "fixed", "input_price", "2"))), null);

    private static ModelPriceRows rows(long version, CustomModelPrice... prices) {
        var now = Instant.now();
        return new ModelPriceRows(version, List.of(prices).stream()
                .map(price -> ModelPriceRow.builder()
                        .id(ID_GENERATOR.generateId())
                        .price(price)
                        .createdAt(now)
                        .createdBy("user")
                        .lastUpdatedAt(now)
                        .lastUpdatedBy("user")
                        .build())
                .toList());
    }

    @Test
    void aListSavedSinceTheSnapshotIsCheckedAgainUnderTheLock() {
        var snapshot = rows(1);
        var checked = CustomModelPriceValidator.validate(request.rows(), List.of());
        assertThat(checked.rows().getFirst().price().modelName()).isNotEqualTo(model);

        var validation = ModelPriceServiceImpl.validationUnderLock(request, snapshot, checked, rows(2, saved));

        assertThat(validation.rows()).extracting(ModelPriceDraft::price).containsExactly(saved);
    }

    @Test
    void anUnchangedListKeepsTheSnapshotsValidation() {
        var snapshot = rows(1, saved);
        var checked = CustomModelPriceValidator.validate(request.rows(), List.of(saved));

        var validation = ModelPriceServiceImpl.validationUnderLock(request, snapshot, checked, rows(1, saved));

        assertThat(validation).isSameAs(checked);
    }
}
