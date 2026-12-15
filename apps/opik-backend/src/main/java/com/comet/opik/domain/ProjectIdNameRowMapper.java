package com.comet.opik.domain;

import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Maps a project's {@code id} and {@code name} columns into {@link ProjectIdName} by calling its constructor directly:
 * JDBI's constructor mapper reflects over every parameter again on each query.
 */
public class ProjectIdNameRowMapper implements RowMapper<ProjectIdName> {

    @Override
    public ProjectIdName map(ResultSet rs, StatementContext ctx) throws SQLException {
        return new ProjectIdName(UUID.fromString(rs.getString("id")), rs.getString("name"));
    }
}
