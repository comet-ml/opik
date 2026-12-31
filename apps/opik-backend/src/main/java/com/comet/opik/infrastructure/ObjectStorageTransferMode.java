package com.comet.opik.infrastructure;

import com.comet.opik.infrastructure.db.HasValue;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.Optional;
import java.util.stream.Collectors;

@Getter
@RequiredArgsConstructor
public enum ObjectStorageTransferMode implements HasValue {

    DIRECT("direct"),

    PROXY("proxy");

    @JsonValue
    private final String value;

    /**
     * An unset or blank environment variable reaches the config as a YAML null, which never gets here.
     */
    @JsonCreator
    public static ObjectStorageTransferMode fromValue(String value) {
        return findByValue(value)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown object storage transfer mode, expected one of %s, value '%s'".formatted(
                                Arrays.stream(values())
                                        .map(ObjectStorageTransferMode::getValue)
                                        .map("'%s'"::formatted)
                                        .collect(Collectors.joining(", ")),
                                value)));
    }

    public static Optional<ObjectStorageTransferMode> findByValue(String value) {
        String stripped = StringUtils.strip(value);
        return Arrays.stream(values())
                .filter(candidate -> candidate.value.equalsIgnoreCase(stripped))
                .findFirst();
    }
}
