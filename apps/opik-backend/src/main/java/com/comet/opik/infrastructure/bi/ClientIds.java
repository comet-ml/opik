package com.comet.opik.infrastructure.bi;

import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.util.Optional;
import java.util.regex.Pattern;

/** The anonymous client identifiers in the shapes the clients send them; a value of any other shape is no identifier. */
@UtilityClass
public class ClientIds {

    // A SHA-256 hex digest from the SDKs, a UUID from the frontend.
    private static final Pattern SDK_CLIENT_ID = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern BROWSER_ID = Pattern
            .compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    public static Optional<String> sdkClientId(@Nullable String header) {
        return Optional.ofNullable(header).filter(id -> SDK_CLIENT_ID.matcher(id).matches());
    }

    public static Optional<String> browserId(@Nullable String header) {
        return Optional.ofNullable(header).filter(id -> BROWSER_ID.matcher(id).matches());
    }
}
