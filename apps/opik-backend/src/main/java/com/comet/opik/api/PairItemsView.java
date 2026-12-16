package com.comet.opik.api;

import com.comet.opik.infrastructure.db.HasValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum PairItemsView implements HasValue {
    ALL("all"),
    NEW_FAILURES("new_failures");

    private final String value;

    public static PairItemsView fromString(String value) {
        for (var view : values()) {
            if (view.value.equals(value)) {
                return view;
            }
        }
        throw new IllegalArgumentException("Unsupported pair items view");
    }
}
