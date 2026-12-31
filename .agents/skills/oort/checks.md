What a reviewer, person or agent, checks in a change to Opik's UI. `/oort-review` runs every check in this file on the lines a change adds. Each check has a short name, so a report can say "said-twice failed at `TracesPage.tsx:118`" and a reader knows the problem before looking it up.

## How to report

- **Check only what the change adds or alters.** Existing code the change did not touch is out of scope, even if it breaks a rule.
- **Report a failed check as:** its name, file and line, what is wrong, and the fix from the file the check points to.
- **Must** checks block the merge. **Should** checks need a reason in the PR description if they are not fixed.
- **Don't report what a shared component does by itself,** such as `ConfirmDialog` having no pending state. That is fixed in the component.
- **When unsure, ask.** Report a question instead of a failure, saying what you could not tell.
- **Report failures only.** No list of passed checks, no praise, no summary of the PR.

## Automatic checks

`npm run lint:oort` in `apps/opik-frontend` runs these on the lines your branch adds, new and uncommitted files included. Lines you only moved or indented don't count. It also runs in pre-commit and on every PR. It leaves out `src/ui/`, tests, stories and the lines that define a color (`--name: #...`). Each one is a Must, and the lint rule has the check's own name.

**To keep a line on purpose,** put `oort-ignore <check>: <why>` in a comment on that line, or alone on the line above, so the reviewer sees the reason. For duplicate-component, that is line 1 of the file. An agent never adds one by itself: it asks the person first.

### Enforced by lint

- **hex-color: hand-written color.** A hex value in a class or style. Fix: a token from `tokens.md`. Four files whose colors can't be tokens are left out, such as the terminal colors: see `overrides` in `.oxlintrc.oort.json`.
- **arbitrary-value: one-off Tailwind value,** such as `w-[312px]`. Values built from var(), calc() or min() are allowed, since Radix sizes need them. Fix: a token or a value from the scale, see `tokens.md`.
- **raw-element: HTML element instead of a component.** `<button>` or `<table>`. Fix: `Button` or `DataTable`.
- **removed-component: component that is no longer used.** An import of a component in the "No longer used" list in `components.md`. Fix: the component in its "Use when" row.
- **outgoing-component: component on its way out.** A new import of `Loader`, `Sheet`, `SideDialog` or `MorphDialog`. Fix: `Skeleton`, or `ResizableSidePanel` for a side panel.
- **browser-dialog: browser confirm instead of a dialog.** Fix: `ConfirmDialog`.
- **vague-error: error message that says nothing.** "Error" or "Something went wrong". Fix: name what failed and the next step, see `glossary.md`.
- **light-slate-text: low-contrast text.** `text-light-slate`. Fix: `text-muted-slate`.
- **wrong-term: product word not in the glossary.** "LLM-as-a-Judge", "Agent insights", "Add record", "NA". Fix: the term in `glossary.md`.
- **duplicate-component: copy of a shared component.** A new badge, tag, chip or pill that uses no shared one. A new card, button or dialog that uses no shared one is only a warning. Fix: build it on the component `components.md` names for the job.

## Judgment checks

These need reading the changed screen and its PR description. Each is a yes or no question. The file in brackets has the rule and the fix.

### Scope

- **not-in-spec (Must)** Is every button, link, filter, hint and control on the screen in the spec, design or request, or listed under "Not in spec" in the PR? (`principles.md` 3)
- **extra-change (Must)** Does a follow-up change only what it was asked to, and name any other setting it had to change? (`principles.md` 3)
- **one-primary-action (Should)** Does each view have at most one primary action? (`avoid.md`)
- **behavior-change (Must)** If the change alters how something works, as listed in "When this applies", is the PR template from `behavior-changes.md` filled in? Did an agent with no person available change no behavior?

### Words

- **unrequested-hint (Must)** Is there no new hint, info icon, tooltip, subtitle or helper text that the design does not show? Tooltips that icon-button-label or disabled-without-reason ask for do not count. (`principles.md` 1)
- **said-twice (Must)** Is nothing said twice on one screen: label and placeholder, toast and link, title and body? (`principles.md` 1)
- **tooltip-scope (Should)** Are tooltips used only on icon-only controls, disabled controls and cut-off values, in one sentence of 12 words or fewer? (`principles.md` 1)
- **glossary-terms (Must)** Do labels use the terms and verbs in `glossary.md`, in sentence case, with a verb and a noun on buttons?
- **failure-message (Must)** Does every failure message name what failed and the next step? (`glossary.md`)

### Actions

- **pending-state (Must)** Does every submit button show a pending state, and does a failed request keep the user's input? (`avoid.md`)
- **disabled-without-reason (Must)** Does every disabled button say why, with `DisabledTooltip`? (`avoid.md`)
- **icon-button-label (Must)** Does every icon-only button have an `aria-label` and a tooltip that name the action? (`components.md`)
- **delete-vs-clear (Must)** Does deleting use the trash icon and a `ConfirmDialog` that names what will be lost? Do clearing and dismissing use X with no confirmation? (`avoid.md`)
- **side-panel-safety (Should)** Does a side panel with unsaved changes stay open on an outside click, and does Cmd/Ctrl+Enter submit its form? (`avoid.md`)

### Tables and values

- **data-table (Must)** Is the table a `DataTable` with cells from `DataTableCells`? (`components.md`)
- **hover-if-clickable (Should)** Do rows highlight on hover only when they open something? (`avoid.md`)
- **number-columns (Must)** Are units in the column header, with bare values and one precision per column? Are numbers right-aligned in both header and cells? (`avoid.md`)
- **value-format (Must)** Are values formatted by the shared formatters in `glossary.md`, with N/A for a missing value and 0 for zero?
- **truncation-tooltip (Should)** Does cut-off text show in full in a tooltip? (`avoid.md`)

### States and look

- **all-states (Must)** Are the empty, loading, failed and partial states all handled, with a skeleton for loading and a retry for failed? Does a failed load look different from an empty or missing one? (`avoid.md`)
- **empty-state (Should)** Does an empty state have one action, and does a tab with nothing in it stay enabled? (`avoid.md`)
- **library-components (Must)** Are only components from `components.md` used, with no copied code, overridden classes or new variants?
- **consistent-variants (Should)** Does the same element use the same variant everywhere on the screen? (`avoid.md`)
- **fake-affordance (Must)** Does nothing that cannot be clicked look like a button or a link? (`avoid.md`)
- **flat-nesting (Should)** Is there no background or shadow on a block inside a card? Do chevrons point right when closed and down when open? (`avoid.md`)
- **theme-keyboard-color (Must)** Does the screen work in the dark theme, by keyboard, and without relying on color alone? (`principles.md` 4)

### Moving around

- **url-and-back (Should)** Does every view have a URL that restores it, and does a detail page have a way back to its parent? (`principles.md` 6)
- **related-in-side-panel (Should)** Do related items open in a side panel on top of the current view, not on another page? (`behavior-changes.md`)

## Keeping this file true

- Before relying on a new check, run `/oort-review` on the last ten merged frontend PRs. Reword or remove any check that is wrong more often than right.
- Add a check when the same mistake comes up in two reviews, the same rule as `avoid.md`.
- `apps/opik-frontend/REVIEW.md` repeats the judgment checks that can be decided from code, for review bots such as Baz. When you change one of them here, change it there too.
- A new automatic check is a lint rule with the same name, in `apps/opik-frontend/scripts/oort-lint/plugin.mjs`.
