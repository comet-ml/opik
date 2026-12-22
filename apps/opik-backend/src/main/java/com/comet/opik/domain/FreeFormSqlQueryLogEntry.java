package com.comet.opik.domain;

import lombok.Builder;
import lombok.NonNull;

import java.util.List;

/**
 * One {@code system.query_log} entry of a free-form query, initial or shard-side: the {@code <db>.<table>} names it
 * read, those its applied row policies cover, resolved through {@code system.row_policies}, and the workspace and
 * project the row policies bounded it to: the {@code SQL_workspace_id} and {@code SQL_project_id} settings it ran
 * with, empty when it logged none. The lists are copied, so the evidence the post-run check reads cannot change
 * underneath it.
 */
@Builder(toBuilder = true)
public record FreeFormSqlQueryLogEntry(boolean initial, @NonNull String user, @NonNull List<String> tables,
        @NonNull List<String> policyCoveredTables, @NonNull String workspaceId, @NonNull String projectId) {

    public FreeFormSqlQueryLogEntry {
        tables = List.copyOf(tables);
        policyCoveredTables = List.copyOf(policyCoveredTables);
    }
}
