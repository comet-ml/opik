package com.comet.opik.infrastructure;

import com.comet.opik.utils.CommaSeparatedSetDeserializer;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.NonNull;

import java.util.Set;

/** Judge alignment: how often an online LLM judge agrees with people. Off for every workspace by default. */
@Data
public class JudgeAlignmentConfig {

    /** The entry that enables every workspace, those created later included. */
    private static final String EVERY_WORKSPACE = "*";

    /** Read it through {@link #isEnabled(String)}. */
    @NotNull @JsonProperty
    @JsonDeserialize(using = CommaSeparatedSetDeserializer.class)
    private Set<String> enabledWorkspaces;

    public boolean isEnabled(@NonNull String workspaceId) {
        return enabledWorkspaces.contains(EVERY_WORKSPACE) || enabledWorkspaces.contains(workspaceId);
    }
}
