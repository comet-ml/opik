package com.comet.opik.domain.ailabels;

import org.jdbi.v3.sqlobject.statement.SqlQuery;

import java.util.List;

/** The opt-in of earlier versions. Read only to warn about what the config misses; goes away with the table. */
public interface AiLabelWorkspaceDAO {

    @SqlQuery("SELECT workspace_id FROM ai_label_workspaces WHERE enabled = TRUE")
    List<String> enabledWorkspaceIds();
}
