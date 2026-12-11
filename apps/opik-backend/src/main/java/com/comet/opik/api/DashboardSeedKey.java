package com.comet.opik.api;

import com.comet.opik.infrastructure.db.HasValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum DashboardSeedKey implements HasValue {

    PROJECT_OVERVIEW("project_overview", "dashboards/project_overview.json");

    private final String value;
    private final String templateResource;
}
