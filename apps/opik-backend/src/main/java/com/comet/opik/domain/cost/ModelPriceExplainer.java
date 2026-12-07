package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceLine;
import com.comet.opik.api.modelprice.CustomModelPriceMatch;
import com.comet.opik.api.modelprice.CustomModelPriceResolution;
import com.comet.opik.api.modelprice.CustomModelPriceResolveRequest;
import com.comet.opik.api.modelprice.CustomModelPriceUnitLine;
import com.comet.opik.domain.token_usage.SpanUsageFactory;
import com.comet.opik.domain.token_usage.model.SpanUsage;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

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
                .unitLines(match.map(found -> unitLinesOf(request, usage, found.price(), layers))
                        .filter(lines -> !lines.isEmpty())
                        .orElse(null))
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

    // Each line's cost is part of the cost above: a built-in slice's inside the calculator's cost, a unit rate's on
    // top of it. Slices come first, as unit carve-outs take from what they leave.
    private List<CustomModelPriceUnitLine> unitLinesOf(CustomModelPriceResolveRequest request,
            Map<String, Integer> usage, ModelPrice price, PriceLayers layers) {
        if (!price.hasUnitRates() && price.customBuiltInRates().isEmpty()) {
            return List.of();
        }
        String provider = ProviderRegistry.resolve(request.provider(), request.model()).orElse(null);
        SpanUsage spanUsage = SpanUsageFactory.create(provider, usage);
        return Stream.concat(SpanCostCalculator.builtInRateCharges(price, spanUsage).stream(),
                SpanCostCalculator.unitCharges(price, spanUsage).stream())
                .map(charge -> unitLine(charge, layers))
                .toList();
    }

    private CustomModelPriceUnitLine unitLine(UnitCharge charge, PriceLayers layers) {
        UnitRate rate = charge.rate();
        ModelPriceField field = layers.field(rate.fieldKey());
        Optional<BuiltInPricedField> builtIn = ModelPriceField.builtIn(rate.fieldKey());
        String label = field != null
                ? field.label()
                : builtIn.map(BuiltInPricedField::label).orElse(rate.fieldKey());
        String unit = field != null
                ? field.unitValue()
                : builtIn.map(value -> value.unit().getValue()).orElse(PricedFieldUnit.UNIT.getValue());
        return CustomModelPriceUnitLine.builder()
                .fieldKey(rate.fieldKey())
                .label(label)
                .unit(unit)
                .rate(plain(rate.rate()))
                .ratePer(rate.ratePer())
                .partOf(rate.partOf().name().toLowerCase(Locale.ROOT))
                .amount(charge.amount())
                .billed(charge.billed())
                .cost(plain(charge.cost()))
                .textCredit(plain(charge.textCredit()))
                .capped(charge.capped())
                .build();
    }

    private String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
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
