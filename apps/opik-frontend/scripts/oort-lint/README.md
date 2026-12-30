# Oort checks

## Claude Code hooks (opt-in)

The hooks run the Oort checks while Claude Code works, so Claude fixes a broken rule right after the edit that broke it, before anyone reviews the change.

- **Before the first frontend edit of a session:** Claude is reminded to load the `oort` skill, unless it already has.
- **After each change to a file in `apps/opik-frontend/src`,** with an edit tool or from the terminal, even if the command failed or already committed the file: the checks run on the lines your branch adds to that file. If something breaks a rule, Claude gets the list and fixes it. Warnings, such as a new component that may already exist, reach Claude the same way. A clean change says nothing.
- **When Claude finishes:** every file it changed is checked once more. Anything left is reported once, so Claude can fix it or tell you why not.

### Turn them on

From the repository root:

```bash
node apps/opik-frontend/scripts/oort-lint/claude-hook.mjs install
```

This adds the hooks to `.claude/settings.local.json`, your personal settings file, which git ignores. The hooks start with your next Claude Code session. Each checkout and each worktree has its own settings file, so run it in each one you use.

To turn them off:

```bash
node apps/opik-frontend/scripts/oort-lint/claude-hook.mjs uninstall
```

Both commands keep the rest of your settings and your own hooks.

### Good to know

- The hooks need the frontend dependencies (`npm ci` in `apps/opik-frontend`). Without them, or outside a git checkout, they stay silent. If the checks themselves can't run, you see the reason once per session. Neither ever blocks Claude.
- A check adds about 0.3 s to a frontend edit, or about 0.5 s when it finds problems. Every terminal command takes about 0.2 s longer, because the hook asks git what changed. Edits outside `apps/opik-frontend/src` are not checked.
- The hooks remember which files a session changed in `~/.cache/oort-claude-hooks`, one small file per session, removed after 30 days.
- The hooks watch only the checkout where the session started. If Claude works in another worktree, start the session there.
- If you change a frontend file yourself while a session runs, Claude may be told about it too.
- To keep a line on purpose, see `oort-ignore` in `.agents/skills/oort/checks.md`. Claude asks you before it adds one.
- The hooks report the same problems as `npm run lint:oort`: only lines the branch adds, compared with the newer of `origin/main` and `upstream/main`.
