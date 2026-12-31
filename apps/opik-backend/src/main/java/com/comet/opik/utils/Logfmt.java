package com.comet.opik.utils;

import lombok.NonNull;
import lombok.experimental.UtilityClass;

import java.util.Map;
import java.util.stream.Collectors;

/** Formats log fields as {@code key="value"} pairs, which Loki's {@code logfmt} parser reads. */
@UtilityClass
public class Logfmt {

    /**
     * Fields in the map's iteration order, without those that have no value. Quotes, backslashes and control
     * characters are escaped, so that a value can neither end its own field nor start a new line.
     */
    public static String format(@NonNull Map<String, ?> fields) {
        return fields.entrySet().stream()
                .filter(field -> field.getValue() != null)
                .map(field -> "%s=\"%s\"".formatted(field.getKey(), escape(field.getValue().toString())))
                .collect(Collectors.joining(" "));
    }

    private static String escape(String value) {
        var escaped = new StringBuilder(value.length());
        value.codePoints().forEach(codePoint -> {
            if (codePoint == '"' || codePoint == '\\') {
                escaped.append('\\').appendCodePoint(codePoint);
            } else if (isLineBreakOrControl(codePoint)) {
                escaped.append("\\u%04x".formatted(codePoint));
            } else {
                escaped.appendCodePoint(codePoint);
            }
        });
        return escaped.toString();
    }

    private static boolean isLineBreakOrControl(int codePoint) {
        int type = Character.getType(codePoint);
        return Character.isISOControl(codePoint)
                || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR;
    }
}
