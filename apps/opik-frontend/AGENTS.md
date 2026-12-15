# Repository Guidelines

## Scope & Inheritance

- This file contains frontend-specific guidance only.
- Follow `../../AGENTS.md` for shared monorepo workflow, PR, and security policy.
- Before writing frontend code, read the `opik-frontend` skill (`.agents/skills/opik-frontend/SKILL.md`).

## UI Structure

- `apps/opik-frontend/src/v2/` → the Opik UI (layout, pages, pages-shared)
- V2 is the only UI tree; there is no other version to support
- Shared layers: ui/, shared/, api/, types/, store/, hooks/, lib/, constants/, contexts/, plugins/
- Shared components must not be version-aware (no `isV2` props)
