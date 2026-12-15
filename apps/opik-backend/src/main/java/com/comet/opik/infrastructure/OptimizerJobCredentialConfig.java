package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;

import java.util.Base64;

@Data
public class OptimizerJobCredentialConfig {

    public static final int KEY_BYTES = 32;

    @NotNull @JsonProperty
    @ToString.Exclude
    private String key;

    @JsonIgnore
    public boolean isConfigured() {
        return StringUtils.isNotBlank(key);
    }

    @JsonIgnore
    @AssertTrue(message = "key (OPIK_OPTIMIZER_JOB_CREDENTIAL_KEY) must be empty or the padded base64 of 32 random bytes")
    public boolean isKeyValid() {
        if (!isConfigured()) {
            return true;
        }
        // Canonical (padded) base64 only: Java accepts unpadded input, opik-python-backend doesn't.
        String encoded = key.strip();
        try {
            byte[] decoded = Base64.getDecoder().decode(encoded);
            return decoded.length == KEY_BYTES && Base64.getEncoder().encodeToString(decoded).equals(encoded);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}
