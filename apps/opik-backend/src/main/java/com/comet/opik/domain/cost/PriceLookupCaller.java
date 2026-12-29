package com.comet.opik.domain.cost;

import com.comet.opik.infrastructure.db.HasValue;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum PriceLookupCaller implements HasValue {
    SPAN("span"),
    SPEND_LIMIT("spend_limit"),
    RESOLVE("resolve");

    private final String value;
}
