# Sentry MCP Configuration Guide

The repo's `.mcp.json` connects to Sentry's official remote MCP server (`https://mcp.sentry.dev/mcp`) with OAuth.
Claude Code and Cursor both read it (Cursor through `.cursor/mcp.json`). There is no token to create.

## Setup

1. Start the agent in the repo.
2. Sign in: run `/mcp` in Claude Code and choose **opik-sentry**; Cursor asks on first use. A browser window opens for
   Sentry's OAuth and lets you pick the organization.
3. Ask something like "list the latest unresolved issues in project opik-backend". The agent should call a Sentry tool.

To limit the server to one organization or project, use `https://mcp.sentry.dev/mcp/<org>` or
`https://mcp.sentry.dev/mcp/<org>/<project>` in your own config (`claude mcp add --scope local …`), not in the
committed `.mcp.json`.

## What the MCP covers

- Issue details, stack traces, breadcrumbs and activity (`get_issue_details`, `get_event_stacktrace`, …).
- Counts per tag value for one issue, such as release, browser or user (`get_issue_tag_values`).
- Grouped counts across events, for example by message or release (`search_errors` with `count()`), up to 100 rows.
- Traces (`get_trace_details`) and Seer analysis (`analyze_issue_with_seer`).

It does not page through every raw event of an issue (`search_issue_events` returns the newest 100), but the
counts and distributions above are computed by Sentry over all events. `/analyze-sentry-issue` uses only these tools.

## Troubleshooting

- **Signed in to the wrong organization:** run `/mcp`, choose Sentry, clear the authentication, and sign in again.
- **Tools missing:** the server hides some discovery tools when it is scoped to one project; use the plain
  `https://mcp.sentry.dev/mcp` URL.

## Additional Resources

- [Sentry MCP](https://mcp.sentry.dev)
- [Sentry MCP source](https://github.com/getsentry/toolkit)
- [Model Context Protocol](https://modelcontextprotocol.io/)
