# Sentry MCP Configuration Guide

The repo's `.mcp.json` connects to Sentry's official remote MCP server (`https://mcp.sentry.dev/mcp`) with OAuth.
Claude Code and Cursor both read it (Cursor through `.cursor/mcp.json`). There is no token to create for the MCP.

## Setup

1. Start the agent in the repo.
2. Sign in: run `/mcp` in Claude Code and choose **Sentry**; Cursor asks on first use. A browser window opens for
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

It cannot page through **every** event of an issue: `search_issue_events` returns at most 100, with no cursor.

## When a token is still needed

`/analyze-sentry-issue` pages through all events of an issue with Sentry's REST API, which needs a personal token:

1. Create a User Auth Token at <https://sentry.io/settings/account/api/auth-tokens/> with `org:read`,
   `project:read` and `event:read`.
2. Add it to `.env.local` (git-ignored; copy `.env.template` if you don't have one):

   ```bash
   SENTRY_ACCESS_TOKEN=your-user-auth-token-here
   ```

The MCP itself never needs this token.

## Troubleshooting

- **Signed in to the wrong organization:** run `/mcp`, choose Sentry, clear the authentication, and sign in again.
- **Tools missing:** the server hides some discovery tools when it is scoped to one project; use the plain
  `https://mcp.sentry.dev/mcp` URL.

## Additional Resources

- [Sentry MCP](https://mcp.sentry.dev)
- [Sentry MCP source](https://github.com/getsentry/toolkit)
- [Model Context Protocol](https://modelcontextprotocol.io/)
