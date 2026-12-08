package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;

/**
 * How file bytes travel between clients (SDKs, browser, LLM providers) and object storage.
 */
@Getter
@RequiredArgsConstructor
public enum ObjectStorageTransferMode {

    /** Clients get presigned URLs and talk to object storage themselves. */
    DIRECT("direct"),

    /** The backend carries the bytes; clients never reach object storage. */
    PROXY("proxy");

    @JsonValue
    private final String value;

    @JsonCreator
    public static ObjectStorageTransferMode fromString(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        return Arrays.stream(values())
                .filter(mode -> mode.value.equalsIgnoreCase(value.trim()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown object storage transfer mode '%s', expected one of: direct, proxy"
                                .formatted(value)));
    }
}
