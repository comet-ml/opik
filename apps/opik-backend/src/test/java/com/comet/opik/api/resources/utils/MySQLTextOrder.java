package com.comet.opik.api.resources.utils;

import lombok.experimental.UtilityClass;

import java.util.Collection;
import java.util.Comparator;
import java.util.stream.Collectors;

/**
 * The order MySQL's case-insensitive utf8mb4 collations (utf8mb4_0900_ai_ci, utf8mb4_unicode_ci) give the random
 * strings the tests generate, for expectations on an {@code ORDER BY} over a MySQL text column.
 *
 * <p>Podam strings and most generated names are {@code [A-Za-z0-9_]}. The collations sort '_' before digits and
 * digits before letters, case-insensitively. {@link String#CASE_INSENSITIVE_ORDER} and a {@code toLowerCase()} order
 * both put '_' (0x5F) after the digits, so either expectation fails whenever one of the compared strings has '_'
 * where the other has a digit. Mapping '_' below '0' gives the server's order for that alphabet.
 */
@UtilityClass
public class MySQLTextOrder {

    public static final Comparator<String> TEXT = Comparator.comparing(
            (String text) -> text.replace('_', '\u0000'), String.CASE_INSENSITIVE_ORDER);

    /**
     * Tags are stored as a JSON array in a MEDIUMTEXT column and sorted as that text, so they are compared as the same
     * JSON text ({@code ["a","b"]}, in iteration order). For tags in the {@code [A-Za-z0-9_]} alphabet above, its quote,
     * comma and bracket sort in {@link #TEXT} as they do in the collations, which {@code toString()} does not:
     * {@code [ab1]} sorts before {@code [ab]}, and {@code []} first. Other punctuation in a tag is not covered.
     */
    public static final Comparator<Collection<String>> TAGS = Comparator.comparing(
            tags -> tags.stream().map("\"%s\""::formatted).collect(Collectors.joining(",", "[", "]")), TEXT);
}
