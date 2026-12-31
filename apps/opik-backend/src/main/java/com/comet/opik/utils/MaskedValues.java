package com.comet.opik.utils;

import com.comet.opik.infrastructure.EncryptionUtils;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.HttpHeaders;
import lombok.experimental.UtilityClass;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.StringUtils;

import java.util.HashMap;
import java.util.Map;

import static com.comet.opik.infrastructure.EncryptionUtils.maskApiKey;

/**
 * Header values and webhook secret tokens can carry credentials, so responses return them masked, like API keys. A
 * form that saves what it read sends the masked values back, and they resolve to the stored ones.
 */
@UtilityClass
public class MaskedValues {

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
     * are only sent to the URL they were entered for, so a masked value is refused with a changed URL, under a header
     * name that has no stored value, or when it no longer matches the stored value. A Host header is refused too: the
     * URL sets it.
     */
    public static Map<String, String> unmask(Map<String, String> headers, Map<String, String> stored,
            boolean sameUrl) {
        if (MapUtils.isEmpty(headers)) {
            return headers;
        }
        var storedValues = MapUtils.emptyIfNull(stored);
        var unmasked = new HashMap<String, String>(headers.size());
        headers.forEach((name, value) -> {
            validateNotHost(name);
            String storedValue = storedValues.get(name);
            boolean keepStored = validateIsStoredValue("header '%s'".formatted(name), value, storedValue, sameUrl);
            unmasked.put(name, keepStored ? storedValue : value);
        });
        return unmasked;
    }

    /** For values with nothing stored behind them: refuses a masked value or a Host header. */
    public static void validateNoMaskedValues(Map<String, String> headers) {
        unmask(headers, Map.of(), false);
    }

    /** Stored values only go to the URL they were entered for, and the Host header would send them elsewhere. */
    public static void validateNotHost(String headerName) {
        if (HttpHeaders.HOST.equalsIgnoreCase(StringUtils.trim(headerName))) {
            throw new BadRequestException("header '%s' can't be set, the URL sets it".formatted(headerName));
        }
    }

    /**
     * Whether {@code value} is the stored value sent back in its masked form. Any other value shaped like a mask is
     * refused, since it can't be told apart from one: it has to be entered again. So is a stored value that is itself
     * a mask, saved over the real one before masked values were resolved.
     */
    public static boolean validateIsStoredValue(String field, String value, String storedValue, boolean sameUrl) {
        if (!isMasked(value)) {
            return false;
        }
        if (sameUrl && storedValue != null && !isMasked(storedValue) && value.equals(maskApiKey(storedValue))) {
            return true;
        }
        throw new BadRequestException("%s has a masked value, enter its value again".formatted(field));
    }

    /** The shape {@link EncryptionUtils#maskApiKey} gives: asterisks only, or past 12 characters, between the ends. */
    private static boolean isMasked(String value) {
        if (StringUtils.isEmpty(value)) {
            return false;
        }
        String masked = value.length() > 12 ? value.substring(3, value.length() - 3) : value;
        return StringUtils.containsOnly(masked, '*');
    }
}
