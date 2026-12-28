Which color, type and spacing to use in Opik UI. Tokens are being renamed to DS 2.0, one group at a time. Use the "Use today" column. When a group is ready for screens, its rows here change to the new names.

## Rules that always hold

- Never write a color as a hex, rgb or hsl value, and never use an arbitrary Tailwind value such as `bg-[#5154F5]`, `text-[10px]` or `w-[312px]`.
- Choose a token by its job, not by how it looks. Two tokens can look the same today and change apart later.
- Do not use a DS 2.0 name, such as a class with `oort-` in it, until "Use today" lists it. The one exception is a task to move a screen to DS 2.0: then move the whole screen, so old and new colors never mix on it.
- Do not add a token. If none fits the job, follow step 4 in `SKILL.md`.
- If your job is not listed here, use what the closest existing screen uses for the same job.

## Color

The DS 2.0 colors are in `main.scss`, but no screen uses them yet. The full list of classes is in `src/oort/tokens.ts`.

Never turn an old class into a new one by adding `oort-`: `bg-primary` is the brand blue, and `bg-oort-primary` is the page background. Take the new class from this table:

| Job | Use today | DS 2.0 token | DS 2.0 class | Note |
| --- | --- | --- | --- | --- |
| Page, panel and row background | `bg-background` | `background/primary` | `bg-oort-primary` |  |
| Main text | `text-foreground` | `text/primary` | `text-oort-primary` |  |
| Supporting text, labels, sublabels | `text-muted-slate` | `text/secondary` | `text-oort-secondary` |  |
| Text that must be read | Not `text-light-slate` |  |  | It is 2.6:1 on white, below the 4.5:1 minimum |
| Disabled text | The component's disabled state | `text/disabled` | `text-oort-disabled` | Never use disabled styling for text that is not disabled |
| Links | `text-primary` | `text/brand` | `text-oort-brand` | Only for things you can click |
| Primary action | `Button` with its default style | `action/primary` | `bg-oort-action-primary`, inside `Button` | Never apply `bg-primary` to anything that is not a primary action |
| Text on a primary fill | `text-primary-foreground` | `text/on-action` | `text-oort-on-action` |  |
| Dividers and container borders | `border-border` | `border/default` | `border-oort-default`; `bg-oort-border-default` for a line drawn as a background |  |
| Error and destructive | `text-destructive`, `border-destructive` | `status/error/text`; `status/error/default` for a border | `text-oort-status-error`, `border-oort-status-error` |  |
| Warning | `text-warning` | `status/warning/text` | `text-oort-status-warning` | Same red as error today. Always pair it with an icon or words |
| Success | `text-success` | `status/success/text` | `text-oort-status-success` |  |
| Chart series | The `Charts` component's colors | `chart/series-1` to `7` | `fill-oort-chart-series-1` to `7`, inside `Charts` | Never pick chart colors by hand |
| Feature colors (`action-*`, `info-box-*`, `warning-box-*`, `waste-*`, `diff-*`, `template-icon-*`) | Only inside the component that already uses them | Folded into status and accent |  | Do not reuse them on new screens |

## Type

DS 2.0 type styles are designed but not in the code yet. Use the `comet-*` classes.

| Job | Use today | DS 2.0 style |
| --- | --- | --- |
| UI text: buttons, filters, tags, column headers, table text, dates | `comet-body-xs` (12px) | `body-small` |
| The selected item, such as the active nav item | `comet-body-xs-accented` | `body-small-strong` |
| Long reading text: prompts, messages | `comet-body-s` (14px) | `body-medium` |
| Page title | Copy the closest screen | `body-medium-strong` |
| Numbers in tables: scores, costs, durations, tokens | The matching cell from `DataTableCells`, which formats them | `mono-small` |
| Code | `comet-code` | Mono styles |

- Never go below `comet-body-xs`. If something seems to need smaller text, follow step 4 in `SKILL.md`.
- Do not set a font size, weight or family by hand.

## Spacing, size, shape, icons and shadows

These rules are not enforced yet, because the DS 2.0 scales are not in the code.

- **Spacing:** use Tailwind's spacing scale (`p-2`, `gap-3`). No arbitrary values.
- **Sizes:** heights of buttons, inputs and table rows come from the component. Do not override them.
- **Corners:** use the component's radius. Do not add `rounded-*` to a component.
- **Icons:** `lucide-react`, at the size the component sets. Use the icon existing screens use for the same meaning. DS 2.0 moves icons to Material Symbols later.
- **Shadows:** only the ones popovers, menus, side panels and dialogs already have. Pages, sections and cards inside cards have no shadow.

## How this file changes

When a DS 2.0 group is ready for screens (being in `main.scss` is not enough):

1. Replace "Use today" for those rows with the new token, and remove the DS 2.0 columns for them.
2. List the old tokens of that group under "Don't use", with the new token for each.
3. Turn on the lint rule against hand-written values for that group, in changed files.
4. Update the Figma library to the same names.
