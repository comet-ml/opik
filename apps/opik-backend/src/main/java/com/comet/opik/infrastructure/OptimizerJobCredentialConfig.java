package com.comet.opik.infrastructure;

import com.comet.opik.api.validation.Base64Key;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;

@Data
public class OptimizerJobCredentialConfig {

    public static final int KEY_BYTES = 32;

    @NotNull @JsonProperty
    @Base64Key(bytes = KEY_BYTES, message = "key (OPIK_OPTIMIZER_JOB_CREDENTIAL_KEY) must be empty or the padded base64 of 32 random bytes")
    @ToString.Exclude
    private String key;

    @JsonIgnore
    public boolean isConfigured() {
        return StringUtils.isNotBlank(key);
    }
}
