package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;

/**
 * Which object storage API endpoint the backend talks to.
 */
@Getter
@RequiredArgsConstructor
public enum ObjectStorageProvider {

    /** AWS S3. The SDK resolves the endpoint from the region; {@code s3Url} is ignored. */
    AWS("aws"),

    /** Any other S3 API (MinIO, Ceph, GCS interoperability, ...), reached at {@code s3Url} with path-style addressing. */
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
