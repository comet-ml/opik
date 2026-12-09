package com.comet.opik.infrastructure.ratelimit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimited {

    String GENERAL_EVENTS = "general_events"; // User limit
    String WORKSPACE_EVENTS = "workspace_events"; // Workspace limit
    String SINGLE_TRACING_OPS = "singleTracingOps"; // Single tracing operations limit
    String MCP_CLIENT_HEADER = "X-Opik-Client";
    String MCP_CLIENT = "mcp";

    /**
     * Define the custom bucket name for the rate limit.
     *
     * @return the bucket names
     * <br>
     * To define custom bucket names, use the following format:
     * <br>
     * - for simple bucket names: "bucketName"
     * - for bucket names with placeholders: "bucketName:{placeholder}"
     * <br>
     * The placeholders are replaced with the actual values from the request context. Currently, the following placeholders are supported:
     * <br>
     * - {workspaceId}
     * - {apiKey}
     * - {clientIp}
     * */
    String[] value() default {};

    /**
     * Buckets that replace {@link #value()} for requests from the Opik MCP server (the {@link #MCP_CLIENT_HEADER}
     * header set to {@link #MCP_CLIENT}), so agents and the UI or SDKs don't use up each other's budget. Used only
     * when every bucket here is configured; otherwise the request is charged to {@link #value()}.
     * <br>
     * The header is chosen by the client, so this is fairness between well-behaved clients, not access control:
     * a caller that sends it only moves itself into the MCP budget.
     */
    String[] mcpValue() default {};

    boolean shouldAffectWorkspaceLimit() default true;
    boolean shouldAffectUserGeneralLimit() default true;
}
