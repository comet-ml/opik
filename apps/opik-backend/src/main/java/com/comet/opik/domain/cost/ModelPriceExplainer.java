package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceCatalogType;
import com.comet.opik.api.modelprice.CustomModelPriceLine;
import com.comet.opik.api.modelprice.CustomModelPriceMatch;
import com.comet.opik.api.modelprice.CustomModelPriceResolution;
import com.comet.opik.api.modelprice.CustomModelPriceResolveRequest;
import com.comet.opik.api.modelprice.CustomModelPriceUnitLine;
import com.comet.opik.domain.token_usage.SpanUsageFactory;
import com.comet.opik.domain.token_usage.model.SpanUsage;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

@Slf4j
@UtilityClass
class ModelPriceExplainer {

    // Never fails, like the pricing it explains: a span whose breakdown can't be built must not fail a whole batch.
    CustomModelPriceResolution explain(@NonNull CustomModelPriceResolveRequest request, @NonNull PriceLayers layers) {
        Map<String, Integer> usage = Optional.ofNullable(request.usage()).orElse(Map.of());
        PricedCost priced = CostService.price(request.model(), request.provider(), usage, null, layers,
                PriceLookupCaller.RESOLVE);
        var resolution = CustomModelPriceResolution.builder()
                .model(request.model())
                .provider(request.provider())
                .cost(priced.cost().stripTrailingZeros().toPlainString())
                .costSource(priced.source())
                .listVersion(layers.getListVersion())
                .costVersion(CostVersion.of(priced, layers, usage));
        try {
            return withBreakdown(resolution, request, usage, layers).build();
        } catch (RuntimeException exception) {
            log.warn("Failed to explain the price of model '{}', provider '{}'", request.model(), request.provider(),
                    exception);
            return resolution.lines(List.of()).build();
        }
    }

    private CustomModelPriceResolution.CustomModelPriceResolutionBuilder withBreakdown(
            CustomModelPriceResolution.CustomModelPriceResolutionBuilder resolution,
            CustomModelPriceResolveRequest request, Map<String, Integer> usage, PriceLayers layers) {
        Optional<String> resolvedProvider = ProviderRegistry.resolve(request.provider(), request.model());
        Optional<ModelPriceResolver.PriceMatch> match = ModelPriceResolver.resolveForProvider(request.model(),
                resolvedProvider, layers);
        String provider = resolvedProvider.orElse(null);
        SpanUsage spanUsage = SpanUsageFactory.create(provider, usage);
        int tierBasis = SpanCostCalculator.tierBasis(spanUsage);
        CustomModelPriceMatch matched = match.map(ModelPriceExplainer::matchOf).orElse(null);
        List<CustomModelPriceLine> lines = match.map(found -> linesOf(found, tierBasis)).orElse(List.of());
        List<CustomModelPriceUnitLine> unitLines = match.map(found -> unitLinesOf(spanUsage, found.price(), layers))
                .filter(charges -> !charges.isEmpty())
                .orElse(null);
        List<String> rowProviders = match.isEmpty() && provider == null
                ? ModelPriceResolver.rowProvidersOf(request.model(), layers)
                : List.of();
        return resolution.match(matched).lines(lines).unitLines(unitLines)
                .rowProviders(rowProviders.isEmpty() ? null : rowProviders);
    }

    private CustomModelPriceMatch matchOf(ModelPriceResolver.PriceMatch match) {
        return CustomModelPriceMatch.builder()
                .provider(match.provider())
                .nameForm(match.nameForm().name().toLowerCase(Locale.ROOT))
                .row(Optional.ofNullable(match.customRow()).map(ModelPriceMapper.INSTANCE::toRow).orElse(null))
                .targetRow(Optional.ofNullable(match.targetRow()).map(ModelPriceMapper.INSTANCE::toRow).orElse(null))
                .type(typeOf(match))
                .build();
    }

    // Decided as the catalog decides a row's type, so a span's cost card and the Cost center name the row alike.
    private @Nullable CustomModelPriceCatalogType typeOf(ModelPriceResolver.PriceMatch match) {
        CustomModelPrice row = match.customRow();
        if (row == null) {
            return null;
        }
        if (row.kind() == CustomModelPrice.Kind.ALIAS) {
            return CustomModelPriceCatalogType.ALIAS;
        }
        return match.builtIn() != null ? CustomModelPriceCatalogType.OVERRIDE : CustomModelPriceCatalogType.CUSTOM;
    }

    // Rates at the tier the usage's prompt size picks, so a long prompt's lines add up to its cost.
    private List<CustomModelPriceLine> linesOf(ModelPriceResolver.PriceMatch match, int tierBasis) {
        CustomModelPrice decidingRow = match.fixedRow();
        ModelPrice price = match.price();
        return List.of(
                line("input", price.effectiveInputPrice(tierBasis), decidingRow, CustomModelPrice::inputPerMillion),
                line("output", price.effectiveOutputPrice(tierBasis), decidingRow,
                        CustomModelPrice::outputPerMillion),
                line("cache_read", price.effectiveCacheReadInputTokenPrice(tierBasis), decidingRow,
                        ModelPriceMerger::cacheReadPerMillion),
                line("cache_write", price.effectiveCacheCreationInputTokenPrice(tierBasis), decidingRow,
                        ModelPriceMerger::cacheWritePerMillion));
    }

    // A custom rate on a built-in slice such as audio or reasoning bills tokens the input or output already count, so
    // its line is part of the token cost: a reader takes its amount out of the input or output line. Every other line
    // bills on top of the token cost: a unit rate, or on a model priced per second or per character, its own unit.
    private List<CustomModelPriceUnitLine> unitLinesOf(SpanUsage spanUsage, ModelPrice price, PriceLayers layers) {
        return Stream.of(SpanCostCalculator.customSliceCharges(price, spanUsage),
                SpanCostCalculator.customPerUnitCharges(price, spanUsage),
                SpanCostCalculator.unitCharges(price, spanUsage))
                .flatMap(List::stream)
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
                .amount(charge.amount())
                .cost(plain(charge.cost()))
                .build();
    }

    private String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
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
