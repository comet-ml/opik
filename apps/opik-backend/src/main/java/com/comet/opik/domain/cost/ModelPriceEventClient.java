package com.comet.opik.domain.cost;

import com.comet.opik.infrastructure.db.HasValue;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum ModelPriceEventClient implements HasValue {
    OPIK_UI("opik_ui"),
    SDK("sdk"),
    API("api");

    private final String value;
}
