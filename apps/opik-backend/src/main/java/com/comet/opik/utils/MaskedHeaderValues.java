package com.comet.opik.utils;

import com.comet.opik.infrastructure.EncryptionUtils;
import jakarta.ws.rs.BadRequestException;
import lombok.experimental.UtilityClass;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.StringUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.comet.opik.infrastructure.EncryptionUtils.maskApiKey;

/**
 * Header values can carry credentials, so responses return them masked, like API keys. A form that saves what it read
 * sends the masked values back, and they resolve to the stored ones.
 */
@UtilityClass
public class MaskedHeaderValues {

    public static Map<String, String> mask(Map<String, String> headers) {
        if (headers == null) {
            return null;
        }
        var masked = new HashMap<String, String>(headers.size());
        headers.forEach((name, value) -> masked.put(name, value == null ? null : maskApiKey(value)));
        return masked;
    }

    /**
     * Replaces each value equal to the masked stored value of the same header with the stored value. Stored values
     * are only sent to the URL they were entered for, so with a changed URL a masked value is refused, as is one under
     * a header name that has no stored value.
     */
    public static Map<String, String> unmask(Map<String, String> headers, Map<String, String> stored,
            boolean sameUrl) {
        if (MapUtils.isEmpty(headers) || MapUtils.isEmpty(stored)) {
            return headers;
        }
        var masks = stored.values().stream()
                .filter(Objects::nonNull)
                .map(EncryptionUtils::maskApiKey)
                .collect(Collectors.toSet());
        var unmasked = new HashMap<String, String>(headers.size());
        headers.forEach((name, value) -> {
            String storedValue = stored.get(name);
            // an empty value masks to itself, so it is taken as a value, never as a mask
            boolean masked = StringUtils.isNotEmpty(value) && masks.contains(value);
            if (!masked) {
                unmasked.put(name, value);
            } else if (sameUrl && storedValue != null && maskApiKey(storedValue).equals(value)) {
                unmasked.put(name, storedValue);
            } else {
                throw new BadRequestException(
                        "header '%s' has a masked value, enter its value again".formatted(name));
            }
        });
        return unmasked;
    }
}
