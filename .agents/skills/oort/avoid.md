Specific mistakes and what to do instead. `principles.md` says why; this file lists the cases that go wrong most often. If your case is not here and a step in `SKILL.md` does not settle it, follow step 4 there.

## Actions

| Avoid | Instead |
| --- | --- |
| A submit button with no pending state | A spinner inside the `Button` while the request runs |
| A disabled button with no explanation | `DisabledTooltip` saying what is missing, or keep it enabled and show the errors on click |
| An icon-only button with no label | An `aria-label` and a `TooltipWrapper` that name the action |
| A vague label: "Submit", "OK", "Click here" | The action and the object: "Create dataset", "Delete experiment" unless in context (e.g. modal) |
| More than one primary button in a view | One primary action. The rest are different button styles or in a `DropdownMenu` |
| An X icon for deleting data | Trash deletes. X dismisses or clears |
| Deleting data or losing work with no confirmation, or a browser `confirm()` | A `ConfirmDialog` that names what will be lost or `Undo` action for lower-stake actions |
| A different UI for creating the first item than for later ones | One create flow |
| A button, link or filter the spec does not show, such as refresh, row size or copy ID | Flag as under "Not in spec" as suggestion |
| A new modal to edit a single field | Edit it inline, where it is shown. An existing dialog that already edits the field stays |
| A modal where the closest screen uses a side panel, or the reverse | The same container the closest screen uses for the same job |
| A side panel that closes on an outside click and loses unsaved changes | Once a change was made, keep it open, and ask before discarding changes. If no change was made, close on click outside. |
| A form that saves only on click | Cmd/Ctrl+Enter submits, as in other Opik forms |

## Tables and lists

| Avoid | Instead |
| --- | --- |
| A raw `<table>` or the base `table` | `DataTable` |
| A custom cell | The matching cell from `DataTableCells` |
| A unit repeated in every cell | The unit in the column header, bare numbers in the cells, unless cells have different units |
| Different precision in one column | One precision per column |
| Null, zero and "not computed" that look the same | Show each one differently, the way the closest existing table does |
| Rows that open on click on one screen and not on another | Copy how the closest table of the same kind behaves. If tables of that kind differ, follow step 4 in `SKILL.md` |
| The same list in a different order on two tabs | One order |
| A sentence in a cell, such as "28 machines" or "No data yet" | The bare value, with the noun or unit in the column header |
| A hover highlight on rows that do not open anything | No row hover. Only rows that open something highlight |
| Text cut off with no way to read all of it | Truncate with a tooltip that shows the full value |
| A header aligned differently from its cells | Numbers right-aligned in header and cells, text left-aligned in both |

## Messages and states

| Avoid | Instead |
| --- | --- |
| A message titled only "Error" | Name what failed and the next step. If the cause is unknown, still name the action that failed and offer a retry: "Couldn't load traces. Try again." |
| Content that never finishes loading, with no message | After a set time, show the failed state with a retry |
| A failed load that shows "not found" or an empty list | Check for the error first: say what failed and offer a retry. "Not found" is only for something that was deleted or never existed |
| A spinner while content loads | A `Skeleton`. Also for a whole page or panel. `Loader` is being removed |
| An empty area with no message | `PageEmptyState`, `NoData` or `DataTableNoData` |
| Helper text, subtitles or tooltips that explain the UI | A clearer label. If the design shows no hint, propose one in the PR instead of adding it |
| The same message twice, such as a toast and an inline alert, or a toast and a link to the result | Say it once |
| A question-mark or info icon next to a label, tab or column header | A clearer label, and no icon. If the label gets too long ask for info icon approval. |
| An internal error shown to users, such as "project_id must be a UUID" | What failed in plain words and what to do next. Keep the details in the logs. If the cause is unknown, name the action that failed: "Couldn't save the rule. Try again." |
| Two create primary buttons in one empty state | One create action, multiple suggested actions possible. |
| A tab or section disabled because it has no content yet | Keep it enabled and show its empty state |

## Look

| Avoid | Instead |
| --- | --- |
| A raw `<button>` | `Button` |
| Copying a component's code, or overriding its classes, to make a variant | Import the component and use its props. If no prop fits, follow step 4 in `SKILL.md` |
| A new tag, panel, select, loader or empty-state component | The existing one. If none fits, follow step 4 in `SKILL.md` |
| A color written as a hex value | A token |
| A font size or spacing set by hand, such as `text-[10px]` | A type class or spacing value from the scale |
| Color alone to carry meaning, such as a red or green score | Color plus an icon or text |
| A status label styled with the primary border and text | A status without button styling. Copy how the closest existing screen shows the same status |
| Chevron down for closed and up for open | Right for closed, down for open |
| An illustration, header or surface that only works in light mode | The dark version from the design. Check both themes |
| A background or shadow on a block inside a card or code block | One surface. Inner blocks get no extra background or shadow |
| Two variants of the same element on one screen, such as two pill or button styles | The variant the closest screen uses, everywhere on the screen |

## Words

| Avoid | Instead |
| --- | --- |
| Two words for the same thing | The word the rest of Opik uses. If two are in use, follow step 4 in `SKILL.md` |
| Code identifiers on screen, such as `llm_judge` | The display name: "LLM as a Judge" |
| Title Case in labels and headings | Sentence case |
| Text in an AI answer that looks like a link and is not | Only real links get link styling |
| The same words in a label and its placeholder | Keep one. A placeholder shows an example value, not the label again |

## Finding and moving around

| Avoid | Instead |
| --- | --- |
| A detail page with no way back to its parent | A breadcrumb or `BackButton` |
| Making people copy an ID to reach a related trace, dataset, experiment or prompt | A `ResourceLink` to it |
| A view that loses its state when reloaded or shared | A URL that restores the view |
| A filter or search syntax the user has to know | Show the syntax in the field, or offer the keys to pick from |
| A calendar with only previous and next month | Month and year jump, typed dates, presets |

## Adding to this file

Add a row when the same mistake comes up in two reviews. Write "Avoid" as what an agent would actually build, and "Instead" as a component or a one-line rule. Remove a row when a lint rule or test catches it.
