package com.comet.opik.domain.template;

import com.github.mustachejava.Mustache;
import com.github.mustachejava.MustacheException;
import com.github.mustachejava.MustacheFactory;
import com.github.mustachejava.MustacheParser;
import org.apache.commons.lang3.mutable.MutableInt;

import java.io.Reader;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Rejects templates whose sections nest deeper than {@link #MAX_NESTING_DEPTH}. mustache.java compiles each nested
 * section with a recursive call, and rendering and variable extraction recurse the same way, so the bound keeps the
 * stack safe on every path and on any thread.
 */
final class NestingLimitedParser extends MustacheParser {

    static final int MAX_NESTING_DEPTH = 100;

    private static final ThreadLocal<MutableInt> DEPTH = ThreadLocal.withInitial(MutableInt::new);

    NestingLimitedParser(MustacheFactory factory) {
        super(factory);
    }

    @Override
    protected Mustache compile(Reader reader, String tag, AtomicInteger currentLine, String file, String sm,
            String em, boolean startOfLine) {
        if (tag == null) {
            return super.compile(reader, tag, currentLine, file, sm, em, startOfLine);
        }
        var depth = DEPTH.get();
        try {
            if (depth.incrementAndGet() > MAX_NESTING_DEPTH) {
                throw new MustacheException(
                        "Template sections nest too deeply, max depth '%d'".formatted(MAX_NESTING_DEPTH));
            }
            return super.compile(reader, tag, currentLine, file, sm, em, startOfLine);
        } finally {
            depth.decrement();
        }
    }
}
