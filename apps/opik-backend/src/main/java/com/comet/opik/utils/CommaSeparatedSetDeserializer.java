package com.comet.opik.utils;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Binds a comma-separated config value to a set: Dropwizard substitutes env vars as scalars, so a list set through one
 * can't bind to a collection on its own. Entries are stripped and blank ones dropped, so a blank value is an empty set.
 */
public class CommaSeparatedSetDeserializer extends JsonDeserializer<Set<String>> {

    @Override
    public Set<String> deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        return Arrays.stream(StringUtils.defaultString(parser.getValueAsString()).split(","))
                .map(String::strip)
                .filter(StringUtils::isNotEmpty)
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public Set<String> getNullValue(DeserializationContext context) {
        return Set.of();
    }
}
