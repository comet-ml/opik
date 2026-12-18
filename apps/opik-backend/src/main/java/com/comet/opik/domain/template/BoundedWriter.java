package com.comet.opik.domain.template;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.io.Writer;

/** Charges the request's budget before keeping each piece of output, so a render stops as soon as it would exceed it. */
@RequiredArgsConstructor
final class BoundedWriter extends Writer {

    private final @NonNull RenderBudget budget;
    private final StringBuilder output = new StringBuilder();

    @Override
    public void write(char[] chars, int offset, int length) {
        budget.charge(length);
        output.append(chars, offset, length);
    }

    @Override
    public void write(String value, int offset, int length) {
        budget.charge(length);
        output.append(value, offset, offset + length);
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
    }

    @Override
    public String toString() {
        return output.toString();
    }
}
