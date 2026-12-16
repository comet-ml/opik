package com.comet.opik.domain;

import com.comet.opik.infrastructure.db.HasValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum AssertionVerdictOrigin implements HasValue {
    UNKNOWN("unknown"),
    EVALUATED("evaluated"),
    JUDGE_ERROR("judge_error");

    private final String value;
}
