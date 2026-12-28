Which component to use for each job. Find your case in the "Use when" column and import the component next to it. Never use what the "Don't use" column lists. If no row fits, follow step 4 in `SKILL.md`. Do not add a new component.

Base components are imported from `@/ui/<name>`. Shared components are imported from `@/shared/<Name>/<Name>`, with a few exceptions: `SelectionActionBar` and `LoadableSelectBox` live in `@/v2/components/<Name>/`, `DateRangeSelect` and `PrettyLLMMessage` are folders of parts under `@/shared/<Name>/`, and `EnvironmentBadge` is in `@/shared/EnvironmentLabel/`. Import the component and use its props. Do not copy its code or override its classes to make a variant.

Sections: Buttons and actions · Tables · Filters and search · Forms and inputs · Panels, dialogs and overlays · Messages and states · Tags and status · Content · Layout · No longer used

## When there is no component yet

Many common parts of the UI are not shared components yet. If the job you need is not listed here, follow step 4 in `SKILL.md`. Do not create a new shared component.

## While the design system is being cleaned up

Opik is moving to DS 2.0: tokens named by meaning and one component per job. Until each change lands in the code:

- Use the component in the "Component" column, even where a merge is planned. Do not move other screens to it unless the task asks.
- For colors, type, spacing and icons, follow `tokens.md`.
- Planned merges: one side panel, one tag, one select, one search input, one empty state with a failed state, and fewer button styles. The "Don't use" column already points at the target.

## Buttons and actions

| Use when | Component | Don't use |
| --- | --- | --- |
| Any button | `Button` | A raw `<button>` |
| An icon-only button | `Button` with an icon size, an `aria-label` and a `TooltipWrapper` that name the action | An icon with no label or tooltip |
| A menu of actions, on a row or a page | `DropdownMenu` with `DropdownMenuItem` | A custom popover |
| A button with a second set of options | `ButtonWithDropdown` |  |
| Copy to clipboard | `CopyButton` | `ApiKeyCopyButton` |
| Refresh a list | `RefreshButton` |  |
| Export | `ExportToButton` |  |
| Share a link | `ShareURLButton` |  |
| Add a row to a list of fields | `AddItemButton` |  |
| Go back to the parent | `BackButton` |  |
| Switch between sections of a page | `Tabs` |  |
| Switch the view of the same data or select option | `ToggleGroup` | `Tabs` |

## Tables

| Use when | Component | Don't use |
| --- | --- | --- |
| Any table | `DataTable` | The base `table`, a raw `<table>` |
| A cell | The matching cell from `DataTableCells`: `TextCell`, `IdCell`, `TimeCell`, `DurationCell`, `CostCell`, `ListCell`, `TagCell`, `LinkCell`, `ResourceCell`, `StatusCell`, `FeedbackScoreCell`, `CodeCell`, `ErrorCell` | A custom cell |
| A column header | A header from `DataTableHeaders`, such as `HeaderWrapper` or `TypeHeader` |  |
| Pagination | `DataTablePagination` |  |
| Empty table | `DataTableNoData` | `DataTableEmptyState` |
| Choose columns | `ColumnsButton` |  |
| Change row height | `DataTableRowHeightSelector` |  |
| Group rows | `GroupsButton` |  |
| Bar shown when rows are selected | `SelectionActionBar` |  |
| "Select all" across pages | `SelectAllBanner` |  |

## Filters and search

| Use when | Component | Don't use |
| --- | --- | --- |
| Search above a list | `SearchInput` | `ExpandableSearchInput`, `DebounceInput` |
| Filter a list | `FiltersButton` |  |
| Pick a date range | `DateRangeSelect` | `TimePicker`, `TimeInput` on their own |

## Forms and inputs

| Use when | Component | Don't use |
| --- | --- | --- |
| Form structure | `Form`, `Label`, `Description` |  |
| One line of text | `Input` |  |
| Several lines of text | `Textarea`, or `AutoGrowTextarea` when it should grow |  |
| Pick one from a short fixed list | `SelectBox` | The base `Select` directly |
| Pick one from a long or loaded list | `LoadableSelectBox` |  |
| Type freely with suggestions | `Autocomplete` |  |
| Yes or no that applies at once | `Switch` | `Checkbox` |
| Yes or no inside a form, or pick several | `Checkbox` |  |
| Pick one of a few visible options | `RadioGroup`, or `CardSelector` for large options |  |
| A number in a range | `SliderInputControl` | The base `Slider` |
| A secret | `EyeInput` | `ApiKeyInput` |
| Key and value pairs | `KeyValueFieldArray` |  |
| Upload a file | `UploadField` |  |
| Pick a color | `ColorPicker` |  |
| Edit code or JSON | `CodeMirrorEditor` |  |
| Edit a name in place | `InlineEditableText` |  |
| Edit tags | `ManageTagsDialog` |  |

## Panels, dialogs and overlays

| Use when | Component | Don't use |
| --- | --- | --- |
| Confirm before deleting or losing work | `ConfirmDialog` | A custom dialog |
| A short task that blocks the page | `Dialog` |  |
| View or edit one item next to a list | `ResizableSidePanel` | `Sheet`, `SideDialog`, `MorphDialog` |
| Name an icon-only control, or show a cut-off value in full | `TooltipWrapper` | The base `tooltip` directly |
| Why a control is disabled | `DisabledTooltip` |  |
| A preview on hover | `HoverCard` |  |
| Small floating content on click | `Popover` |  |

## Messages and states

| Use when | Component | Don't use |
| --- | --- | --- |
| Tell the user something happened | `toast` |  |
| A message inside the page | `Alert` | `StatusMessage` |
| Loading content | `Skeleton` |  |
| Loading a whole page or panel | `Skeleton` in the shape of what is loading | `Loader`, which is being removed |
| A button that is working | `Spinner` inside the button |  |
| Nothing on a whole page | `PageEmptyState` |  |
| Nothing in a section | `NoData` |  |
| Nothing in a table | `DataTableNoData` |  |
| Something failed to load | No shared component yet. Say what failed and offer a retry, the way the closest existing screen does. |  |
| Explain a concept, only where the design shows an explainer | `ExplainerIcon` for a short hint, `ExplainerDescription` under a title, `ExplainerCallout` for a block | An explainer next to a label, tab or column header. Rename the label instead |

## Tags and status

### Status badges

One spec covers every badge type: `components/Badge.md`, a draft that is not in the repo yet. Once built, each type is imported from `@/shared/Badge`. The components are in Figma (DS 2.0, Badge; Comet staff only). They are not in the code yet. Until each ships, use the component in "Today" and do not add a new status style. When it ships, the "Today" component moves to "Don't use".

| Use when | Today | Becomes | Don't use |
| --- | --- | --- | --- |
| Where a run or job is: queued, running, ready, done, partially failed, failed, canceled, discarded | `StatusDotPill` with the label from `glossary.md` and the dot color `OptimizationStatusTag` uses for the same status | `StatusBadge` | A `Tag` with a status color, a raw status value with `capitalize`, skeleton cells for a running row |
| How a check came out: passed, failed, skipped, scoring error | `StatusTag` in `PassedCell` | `StatusBadge` | `PassFailBadge`, a colored dot with the raw value |
| How serious a Diagnostics issue is | `SeverityTag` | `SeverityBadge` | `IssueSeverityBadge`, hex colors |
| Whether something is enabled or connected | `StatusCell` | `StateBadge` | `RuleEnabledCell`, plain text |
| An unsaved change to a row: added, edited, removed | The left border on dataset items | `ChangeBadge` | A colored border as the only signal |
| The best or baseline item | `TrialStatusPill` with `isBest` | `RoleBadge`, next to the status | "Best" in place of the status |
| The exception a trace threw | `ErrorCell` | On hold: `ErrorBadge` or another pattern |  |
| A pass rate | The number in its cell | The number, colored only past a set threshold | A dot that turns red below 100% |

Map API values to the labels in `glossary.md`, and never show the raw value. A shared mapping function comes with `StatusBadge`; until then, map them where you show them.

### Chips

One component for an entity the screen points to and for short facts about it: `components/Chip.md`, a draft that is not in the repo yet. Not in the code yet. Until it ships, use the component in "Today" and do not add a new pill.

| Use when | Today | Becomes | Don't use |
| --- | --- | --- | --- |
| An entity the user can open: dataset, prompt, project, experiment, run | `NavigationTag` | `Chip` with a link | `ExperimentTag`, which looks like a link and goes nowhere |
| A short fact: date, model, metric, scope | `DateTag` for a creation date, `Tag` with no `variant` for the rest | `Chip` with no action | A new pill such as `QueuePill` or `TopicMetaChip` |

### Tags

One Tag, neutral, with no color prop: `components/Tag.md`. Code in text is `CodeToken`: `components/CodeToken.md`. Both specs are drafts and not in the repo yet. Not in the code yet. Until they ship, follow the rules below, and never give a tag a color to make it stand out or to mean something.

| Use when | Today | Becomes | Don't use |
| --- | --- | --- | --- |
| A label someone added | `TagListRenderer`, `RemovableTag` | `Tag`, removable where editable | A color from `generateTagVariant` |
| An environment | `EnvironmentBadge` | `Tag` type environment |  |
| A stage, Best, Baseline, or another marker | `StageTag`, `TrialStatusPill` | `Tag` with an icon and an accent icon color, as listed in Tag.md | "Best" in place of the status, a status color on the icon |
| A product label: Beta, Built-in, CSV | `Tag` | `Tag`, default | `variant="green"` or any color |
| A variable, field or parameter | `Tag` green or blue | `CodeToken` | A colored tag |

Tags are being cleaned up, so until `Tag` ships, use the same tag the closest existing screen uses for a label, without a color.

- For new work, use the same tag the closest existing screen uses for the same purpose.
- Do not add a new tag component, color or style.
- If you need a tag for something new, follow step 4 in `SKILL.md`.

## Content

| Use when | Component | Don't use |
| --- | --- | --- |
| Show code | `CodeHighlighter` | `SyntaxHighlighter`, `CodeBlockWithHeader`, `CodeSnippet` |
| Show a diff | `TextDiff`, or `PromptDiff` for prompts, both from `@/shared/CodeDiff/` |  |
| Show an LLM message | `PrettyLLMMessage` |  |
| Show markdown | `MarkdownPreview` |  |
| Pick a field from JSON | `JsonTreePopover` |  |
| Show JSON | What the closest screen uses |  |
| Turn URLs in text into links | `LinkifyText` |  |
| Long text that expands | `SingleLineExpandableText`, `ExpandableSection` |  |
| A link to a project, dataset, experiment or prompt | `ResourceLink` | A plain link |
| A comment | `UserComment` |  |
| Images, audio and files | `attachments`, `AudioPlayer` |  |
| A chart | A chart from `Charts`: `LineChart`, `BarChart` or `RadarChart` |  |
| A chart in a custom view or custom widget | `VegaChart` |  |
| A custom view or custom widget | `SandboxedView` |  |
| A diagram | `MermaidDiagram` |  |
| Progress of a long job | `ProgressBar` |  |

## Layout

| Use when | Component | Don't use |
| --- | --- | --- |
| Toolbar that stays visible above a list | `PageBodyStickyContainer` |  |
| A boxed group of content | `Card` |  |
| A single number with a label | `StatCard` |  |
| Sections that open and close | `Accordion` |  |
| A line between groups | `Separator` |  |
| Two areas the user can resize | `ResizablePanelGroup` from `@/ui/resizable` |  |

## No longer used

These have no uses in the product. Do not use or import them. They will be removed.

`TokenCount`, `TimeRangeToggle`, `GitHubCallout`, `DataTableEmptyState`, `ConfigurationVersionTag`
