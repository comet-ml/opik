package com.comet.opik.utils;

import com.comet.opik.infrastructure.EncryptionUtils;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.Objects;

@Slf4j
public class MaskedSecretTokenSerializer extends JsonSerializer<String> {

    @Override
    public void serialize(String value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
        Objects.requireNonNull(gen, "gen must not be null");

        if (value == null) {
            gen.writeNull();
            return;
        }

        gen.writeString(mask(value));
    }

    /** The masked token that a read returns for the stored, encrypted one. */
    private static String mask(String encrypted) {
        return EncryptionUtils.maskApiKey(decryptOrKeep(encrypted));
    }

    /** The value a read masks: the decrypted token, or the stored one when it can't be decrypted. */
    public static String decryptOrKeep(@NonNull String encrypted) {
        try {
            return EncryptionUtils.decrypt(encrypted);
        } catch (SecurityException e) {
            log.debug("Failed to decrypt the secret token, using the stored value.", e);
            return encrypted;
        }
    }
}
