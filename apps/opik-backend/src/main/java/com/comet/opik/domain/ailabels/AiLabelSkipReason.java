package com.comet.opik.domain.ailabels;

import com.comet.opik.infrastructure.db.HasValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Why a (trace, task) pair is never submitted: the {@code error_code} of its {@code skipped} status. */
@Getter
@RequiredArgsConstructor
public enum AiLabelSkipReason implements HasValue {

    /** No input or output in the trace or any of its spans: a label could only restate its name. */
    EMPTY("empty");

    private final String value;
}
