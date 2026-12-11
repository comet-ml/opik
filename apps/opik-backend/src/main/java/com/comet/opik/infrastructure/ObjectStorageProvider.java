package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;

@Getter
@RequiredArgsConstructor
public enum ObjectStorageProvider {

    AWS("aws"),

    S3_COMPATIBLE("s3-compatible");

    @JsonValue
    private final String value;

    @JsonCreator
    public static ObjectStorageProvider fromString(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        return Arrays.stream(values())
                .filter(provider -> provider.value.equalsIgnoreCase(value.trim()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown object storage provider '%s', expected one of: aws, s3-compatible"
                                .formatted(value)));
    }
}
