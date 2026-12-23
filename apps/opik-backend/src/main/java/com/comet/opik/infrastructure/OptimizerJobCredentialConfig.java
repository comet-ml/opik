package com.comet.opik.infrastructure;

import com.comet.opik.api.validation.Base64Key;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import org.apache.commons.lang3.StringUtils;

@Builder(toBuilder = true)
public record OptimizerJobCredentialConfig(
        @NotNull @Base64Key(bytes = OptimizerJobCredentialConfig.KEY_BYTES, message = "key (OPIK_OPTIMIZER_JOB_CREDENTIAL_KEY) must be empty or the padded base64 of {bytes} random bytes") String key) {

    public static final int KEY_BYTES = 32;

    @JsonIgnore
    public boolean isConfigured() {
        return StringUtils.isNotBlank(key);
    }

    @Override
    public String toString() {
        return "OptimizerJobCredentialConfig{key='*******'}";
    }

    /** Hand-declared so that Lombok's toString, which would print the key, isn't. */
    public static class OptimizerJobCredentialConfigBuilder {
        @Override
        public String toString() {
            return "OptimizerJobCredentialConfigBuilder{key='*******'}";
        }
    }
}
