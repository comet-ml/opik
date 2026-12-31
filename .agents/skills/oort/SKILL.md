---
name: oort
description: "Opik's design system (Oort): which component to use for each job, UI mistakes to avoid, and how to change an existing pattern. Use when building or changing any screen, component, form, table, button, dialog, message, empty state or style in apps/opik-frontend."
---

# Oort

Oort is Opik's design system: how Opik's UI should look and behave.

## Building or changing Opik UI

Follow these steps in order. When a step leaves a choice open, decide by `principles.md`.

1. **Look for what is already there, then find the component.** Search the screen, its row menus and its dialogs for what was asked. If the app already does it, say where and change no code; if people miss it, propose a clearer label or place. Otherwise, look up the job in `components.md` and import that component. If two fit, pick the one whose "use when" matches and say why in the PR. Never copy a component's code or override its styles to make a variant.
2. **Build only what the spec shows.** No extra buttons, links, hints, tooltips or helper text. The name of an icon-only button, the reason a control is disabled, the full text of a cut-off value and the states in the checklist are required, so they don't count as extra. Anything you think is missing goes under "Not in spec" in the PR.
3. **Choose a pattern before writing text.** Rename instead of adding a hint, use buttons instead of questions, show a diff instead of describing a change. Never say the same thing twice on one screen.
4. **If something doesn't fit, stop.** A missing prop, no component for the job, data the API doesn't return, or a rule that doesn't fit your case:
   - If a person is available, ask. Name what's missing and which existing screen comes closest.
   - If not, use the closest existing component, build nothing new, and describe the gap in the PR.
   - For missing data, change no code yet, in the backend either: name the missing field and the closest values that exist, and let a person choose.
5. **If your change alters existing behavior,** read `behavior-changes.md` before writing code.
6. **Before you finish,** run `npm run lint:oort` in `apps/opik-frontend` and fix what it reports. If a line should stay as it is, tell the user why. Then check your work against `avoid.md` and the checklist below.

### Checklist

- [ ] Only registry components and tokens; no raw colors, sizes or copied markup
- [ ] Nothing on screen that isn't in the spec, or it's listed under "Not in spec"
- [ ] No new hints, tooltips or helper text; no text repeated on screen
- [ ] Glossary terms and display names in sentence case; no code identifiers
- [ ] Empty, loading (skeleton), failed (what failed, and a retry), long content, hover, focus, dark and narrow states work
- [ ] Every control is named by its action and reachable by keyboard
- [ ] Numbers have units; aggregates show n
- [ ] PR lists uncertain choices: which component or token, and why

## Which file to open

| When you are | Open |
| --- | --- |
| Building or changing any screen | `avoid.md` |
| Choosing which component to use | `components.md` |
| Changing how something behaves | `behavior-changes.md` |
| Making a decision the steps do not settle | `principles.md` |
| Choosing a color, font size, spacing or icon | `tokens.md` |
| Writing a label, message or number | `glossary.md` |

Before opening a PR, run `/oort-review` on your branch and fix every failed Must check, or explain it in the PR description.

Until a guide exists for your case, copy how the closest existing screen does it, and ask design if you are unsure.

## Who owns what

Whoever ships a change owns its result, including checking how it did. Design owns the patterns and whether they still fit together across the product. Anyone can use a pattern as it is. If your change alters how a pattern behaves, read `behavior-changes.md`, tell design, and ship. Nobody waits for approval, and design may change the pattern afterward to keep it one thing. An agent does not change a pattern's behavior on its own: it follows step 4 and leaves the decision to a person.

## Example

Request: "Add a way to delete a dataset from the datasets list."

The row menu already has this today, so the right answer is to say where it is and change nothing (step 1). If it did not:

A good result:

- A delete item with a trash icon in the row's `DropdownMenu`, built with `DropdownMenuItem` and `variant="destructive"`. Not an X icon.
- A `ConfirmDialog` that names the dataset and says it cannot be undone.
- A `toast` when it is done. If it fails, a message that names what failed and what to do next.
- Added to the existing datasets table, not a new list.

A bad result:

- An X icon or a delete button in every row.
- Helper text under the dialog title explaining what deleting does.
- A new "Manage datasets" page or a separate list.
- A browser `confirm()` prompt instead of `ConfirmDialog`.
