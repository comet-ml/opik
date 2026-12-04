package com.comet.opik.domain.cost;

import lombok.experimental.UtilityClass;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * The version of a span priced with built-in prices, hashed here from the bundled price files rather than read from
 * {@link ModelPriceTable}, so a test that compares against it checks the fingerprint too.
 */
@UtilityClass
public class BuiltInPricesVersion {

    public final String VERSION = "1.1;b" + sha256Prefix();

    private String sha256Prefix() {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var file : List.of(ModelPriceTable.MODEL_PRICES_FILE, ModelPriceTable.MODEL_PRICES_OPENROUTER_FILE,
                    ModelPriceTable.MODEL_PRICES_OVERRIDES_FILE)) {
                try (var content = Objects.requireNonNull(
                        BuiltInPricesVersion.class.getClassLoader().getResourceAsStream(file), file)) {
                    digest.update(file.getBytes(StandardCharsets.UTF_8));
                    digest.update(content.readAllBytes());
                }
            }
            return HexFormat.of().formatHex(digest.digest()).substring(0, 8);
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
