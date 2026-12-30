# Reviewing frontend changes

Oort is Opik's design system. These are the Oort checks a reviewer can decide by reading code. `.agents/skills/oort/checks.md` has the full list.

**What to check**

- Only the lines the change adds or edits. Code that was moved or re-indented was already there.
- Not `src/ui/`, tests or stories, and not what a shared component does by itself.
- Not what the Oort lint reports: hex colors, one-off Tailwind values, raw `<button>` or `<table>`, `text-light-slate`, removed components, and the words "LLM-as-a-Judge", "Agent insights", "Add record" and "NA".
- Not what the PR description or a code comment says was done on purpose.
- If the answer is in a parent component the PR doesn't show, don't guess and don't comment.

**How to comment**

- Start with the check's name, such as "icon-button-label", then say what the user will see and how to fix it.
- Comment once per check in a PR, on the clearest line, and name the other places there.

## Actions

- **icon-button-label:** a button that shows only an icon has no `aria-label`, or no tooltip that names the action. Fix: add both, the tooltip with `TooltipWrapper`.
- **disabled-without-reason:** a button is disabled because something is missing or not allowed, and nothing says why. Fix: `DisabledTooltip` with the reason. A button that is disabled only while its request runs or its data loads is fine.
- **pending-state:** while a button's request runs, the button looks the same as before or can be clicked again. Or a failed request closes the form and loses what the user typed. Fix: a spinner in the `Button` while it runs, and close the form only on success.
- **delete-vs-clear:** data is deleted for good without a `ConfirmDialog` that names what will be lost, or the delete button has an X icon. Fix: a trash icon and `ConfirmDialog`. Clearing a field, a filter or a selection uses X and needs no dialog. Report a wrong icon even when the dialog would be in a parent.

## States

- **all-states:** a failed request looks the same as an empty or missing one, because the code checks for no data and never for the error. Fix: check the error first, say what failed and offer a retry. Extra detail that is simply left out when its request fails is fine.
- **failure-message:** a message doesn't name what failed, or is only the raw error from the browser or the server. Fix: what failed and the next step: "Couldn't save the rule. Try again." A clear sentence with the cause added to it is fine.

## Tables and values

- **value-format:** a cost, duration, date or score is formatted by hand, with `toFixed`, `toLocaleString` or a template string, although `glossary.md` names a shared formatter for it. Fix: that formatter. Don't comment when the glossary names none, as for percentages.
- **truncation-tooltip:** text that users write, or a name that can be long, is cut off with `truncate` or `line-clamp`, and hovering it doesn't show all of it. Fix: `TooltipWrapper` with the full text. A `title` attribute is enough.

## Words

- **said-twice:** two texts that show at the same time tell the user the same thing, such as a status line and a warning, or a toast and an inline alert. Fix: keep one. For a placeholder, comment only if it repeats the label and adds nothing.
- **glossary-terms:** a label uses Title Case, a code identifier, or a word from the "Don't say" column of `.agents/skills/oort/glossary.md`. Fix: the term from the glossary, in sentence case.
- **unrequested-hint:** a new info icon, subtitle or helper text explains the screen, and the PR description doesn't mention it. Ask whether the design shows it.
