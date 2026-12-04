package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceLine;
import com.comet.opik.api.modelprice.CustomModelPriceMatch;
import com.comet.opik.api.modelprice.CustomModelPriceResolution;
import com.comet.opik.api.modelprice.CustomModelPriceResolveRequest;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

@UtilityClass
class ModelPriceExplainer {

    CustomModelPriceResolution explain(@NonNull CustomModelPriceResolveRequest request, @NonNull PriceLayers layers) {
        Map<String, Integer> usage = Optional.ofNullable(request.usage()).orElse(Map.of());
        PricedCost priced = CostService.price(request.model(), request.provider(), usage, null, layers);
        Optional<ModelPriceResolver.PriceMatch> match = ModelPriceResolver.resolve(request.model(),
                request.provider(), layers);
        return CustomModelPriceResolution.builder()
                .model(request.model())
                .provider(request.provider())
                .cost(priced.cost().stripTrailingZeros().toPlainString())
                .costSource(priced.source())
                .listVersion(layers.getListVersion())
                .match(match.map(ModelPriceExplainer::matchOf).orElse(null))
                .lines(match.map(ModelPriceExplainer::linesOf).orElse(List.of()))
                .build();
    }

    private CustomModelPriceMatch matchOf(ModelPriceResolver.PriceMatch match) {
        return CustomModelPriceMatch.builder()
                .provider(match.provider())
                .nameForm(match.nameForm().name().toLowerCase(Locale.ROOT))
                .row(Optional.ofNullable(match.customRow()).map(ModelPriceMapper.INSTANCE::toRow).orElse(null))
                .targetRow(Optional.ofNullable(match.targetRow()).map(ModelPriceMapper.INSTANCE::toRow).orElse(null))
                .build();
    }

    private List<CustomModelPriceLine> linesOf(ModelPriceResolver.PriceMatch match) {
        CustomModelPrice decidingRow = fixedRowOf(match);
        ModelPrice price = match.price();
        return List.of(
                line("input", price.inputPrice(), decidingRow, CustomModelPrice::inputPerMillion),
                line("output", price.outputPrice(), decidingRow, CustomModelPrice::outputPerMillion),
                line("cache_read", price.cacheReadInputTokenPrice(), decidingRow,
                        CustomModelPrice::cacheReadPerMillion),
                line("cache_write", price.cacheCreationInputTokenPrice(), decidingRow,
                        CustomModelPrice::cacheWritePerMillion));
    }

    private @Nullable CustomModelPrice fixedRowOf(ModelPriceResolver.PriceMatch match) {
        CustomModelPrice row = match.customRow();
        return row != null && row.kind() == CustomModelPrice.Kind.FIXED ? row : match.targetRow();
    }

    private CustomModelPriceLine line(String name, BigDecimal perToken, @Nullable CustomModelPrice row,
            Function<CustomModelPrice, BigDecimal> field) {
        boolean fromOrganization = row != null && field.apply(row) != null;
        CostSource source = fromOrganization
                ? CostSource.ORGANIZATION
                : perToken.signum() > 0 ? CostSource.BUILT_IN : CostSource.NONE;
        return CustomModelPriceLine.builder()
                .name(name)
                .ratePerMillion(perToken.movePointRight(6).stripTrailingZeros().toPlainString())
                .source(source)
                .build();
    }
}
