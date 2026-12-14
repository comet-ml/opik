package com.comet.opik.domain;

import com.comet.opik.api.Dashboard;
import com.comet.opik.api.DashboardSeedKey;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.inject.Singleton;
import lombok.NonNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Singleton
class DashboardSeedTemplates {

    private final Map<DashboardSeedKey, Dashboard> templates = Arrays.stream(DashboardSeedKey.values())
            .collect(Collectors.toUnmodifiableMap(Function.identity(), DashboardSeedTemplates::load));

    Dashboard get(@NonNull DashboardSeedKey seedKey) {
        return templates.get(seedKey);
    }

    private static Dashboard load(DashboardSeedKey seedKey) {
        try {
            return JsonUtils.readJsonFile(seedKey.getTemplateResource(), new TypeReference<Dashboard>() {
            });
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
