# Slack MCP Setup

`/send-code-review-slack` posts to `#code-review` through **Slack's official MCP server**, as your own account.
There is no token or Docker container to set up.

Slack's server only works through a registered Slack app, so it is not in the repo's `.mcp.json`. Connect it once
in your agent instead:

- **Claude Code**: install the Slack plugin (`slack-by-salesforce`), then run `/mcp` and sign in to Slack.
- **Cursor**: connect Slack from Cursor's integrations.
- **Other agents**: use their Slack connector, if they have one.

Your workspace admin may have to approve the Slack app the first time.

## Check it works

Ask the agent to find the `#code-review` channel. It should call `slack_search_channels` and return its ID.

## Without the Slack MCP

`/generate-code-review-slack-command` drafts the same message for you to paste into Slack by hand. It needs no
Slack access.

## Troubleshooting

- **`not_in_channel`**: join `#code-review`, then retry.
- **Slack tools missing**: the integration is not connected in this session; run `/mcp` (Claude Code) and sign in.
