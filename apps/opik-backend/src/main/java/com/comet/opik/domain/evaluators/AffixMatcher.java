package com.comet.opik.domain.evaluators;

import com.comet.opik.api.filter.FieldType;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.Strings;

import java.util.Collection;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * In-memory {@code starts_with} and {@code ends_with}, shared by the trace, span and thread filter evaluation.
 * {@link FieldType#STRING_EXACT} fields match with case, like in the analytics filters, and the rest ignore it.
 * A collection matches if any of its elements does, like {@code contains} here. That includes a JSON array under a
 * metadata key, which the analytics filters never match.
 */
@UtilityClass
class AffixMatcher {

    static boolean startsWith(@NonNull FieldType fieldType, Object fieldValue, String filterValue) {
        return anyMatch(fieldValue, value -> stringsFor(fieldType).startsWith(value, filterValue));
    }

    static boolean endsWith(@NonNull FieldType fieldType, Object fieldValue, String filterValue) {
        return anyMatch(fieldValue, value -> stringsFor(fieldType).endsWith(value, filterValue));
    }

    private static Strings stringsFor(FieldType fieldType) {
        return fieldType == FieldType.STRING_EXACT ? Strings.CS : Strings.CI;
    }

    private static boolean anyMatch(Object fieldValue, Predicate<String> predicate) {
        Stream<?> values = fieldValue instanceof Collection<?> collection
                ? collection.stream()
                : Stream.ofNullable(fieldValue);
        return values.filter(Objects::nonNull).map(Object::toString).anyMatch(predicate);
    }
}
