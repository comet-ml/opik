package com.comet.opik.domain;

import com.comet.opik.api.Project;
import lombok.NonNull;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * The two fields ingestion reads from a project: its id, bound to every trace and span, and its name.
 */
public record ProjectIdName(@NonNull UUID id, @NonNull String name) {

    public static ProjectIdName from(@NonNull Project project) {
        return new ProjectIdName(project.id(), project.name());
    }

    /**
     * Calls the constructor directly: JDBI's constructor mapper reflects over every parameter again on each query.
     */
    public static class Mapper implements RowMapper<ProjectIdName> {
        @Override
        public ProjectIdName map(ResultSet rs, StatementContext ctx) throws SQLException {
            return new ProjectIdName(UUID.fromString(rs.getString("id")), rs.getString("name"));
        }
    }
}
