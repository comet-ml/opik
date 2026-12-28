The words Opik uses for things, actions and values. Use them in every label, title, button, message and Ollie answer. If you need a word that is not here, follow step 4 in `SKILL.md` instead of inventing one.

- Use the word in the "Term" column, in sentence case. Capitalize it only at the start of a label or sentence: "Create test suite", "Add to dataset". The one exception is LLM as a Judge.
- Words in "Don't say" are wrong in the UI, even where older screens still use them.
- Never show a code identifier or an internal name. Show the term.

## Things in the product

| Term | Meaning | Don't say |
| --- | --- | --- |
| Organization | The account that owns workspaces and billing | Company, account |
| Workspace | Where a team's projects live | Organization, team |
| Project | The home for one application: its traces, experiments, datasets, test suites and prompts | App, workspace |
| Trace | One run of the user's application, from input to output | Log, run, request |
| Span | One step inside a trace, such as an LLM call or a tool call | Step, call |
| Thread | Traces that belong to one conversation | Conversation, session, chat |
| Logs | The page that lists traces, threads and spans. In text, name what is meant: "3 traces", not "3 logs" |  |
| Execution logs | Messages a rule or job writes about its own run | Logs |
| Dataset | Items with inputs, and optional expected outputs, that experiments run on and score with metrics | Test set, eval set |
| Test suite | Items that each carry assertions. Experiments on it report pass or fail | Evaluation suite, test set |
| Item source | A dataset or a test suite. Only where the text covers both |  |
| Item | One entry in a dataset or test suite | Record, row, example |
| Assertion | A plain-language statement an LLM judge checks against an output, such as "Answers in French" | Check, test case |
| Experiment | One run of an application over a dataset or test suite, with its scores | Eval run, evaluation |
| Metric | The method that computes a score, such as Hallucination or Exact match | Scorer |
| Feedback score | A named value stored on a trace, span or thread, from a metric, a rule or a person | Rating, metric |
| LLM as a Judge | A metric that asks an LLM to score an output | `llm_judge`, LLM-as-a-Judge, LLM as a judge |
| Online evaluation rule | A rule that scores new traces or threads automatically. "Rule" is fine once the full name is on screen | Automation, monitor |
| Annotation queue | Traces or threads waiting for people to score them | Review queue |
| Annotator | The role of a person who scores items in annotation queues. The action is Annotate | Reviewer, labeler, Annotate (as a role) |
| Prompt | A versioned template kept in the prompt library | Template |
| Prompt version | One saved version of a prompt | Revision |
| Prompt playground | The page for running a prompt against models and items | Playground, when both playgrounds could be meant |
| Agent playground | The page for running the user's agent with different settings | Playground, when both playgrounds could be meant |
| Optimization run | A run that searches for a better prompt | Optimization, study |
| Trial | One candidate prompt tried in an optimization run | Attempt, iteration |
| Dashboard | A page of widgets | Board, report |
| Widget | One chart, number or table on a dashboard | Panel, card |
| Diagnostics | Ollie's scan of a project's traces for recurring problems | Agent insights, insights |
| Issue | One recurring problem that Diagnostics found | Insight, finding |
| Topic | A group of user requests about the same subject, found automatically | Cluster, category |
| Alert | A notification sent when a condition is met, such as an error rate threshold | Monitor |
| Guardrail | A check that blocks or flags unsafe inputs or outputs | Filter, policy |
| Ollie | Opik's assistant | The AI, copilot, the agent |
| Custom view, Custom widget | A view or widget built from a user's request, by Ollie or another agent. Always carries an AI label saying who built it | Generated view, custom HTML, gen UI |

## Actions

| Verb | Use when | Don't say |
| --- | --- | --- |
| Create | Making something new | New, Add |
| Add | Putting something that exists into something else: "Add to dataset" | Create |
| Delete | Destroying data for good. Always confirmed. Trash icon | Remove |
| Remove | Taking something out of a container. It still exists elsewhere | Delete |
| Clear | Emptying a field, a filter or a selection. X icon | Reset, Delete |
| Edit | Opening something to change it | Update, Modify |
| Save | Keeping changes | Submit, Update |
| Cancel | Leaving a form without keeping changes | Discard |
| Close | Dismissing a panel or dialog with nothing to save. For a Diagnostics issue, marking it done with a reason: Resolved or Not useful | Dismiss, Archive |
| Run | Starting an experiment, optimization, playground call or diagnostic | Execute, Start, Launch |
| Compare | Opening two or more experiments side by side | Diff |
| Copy | Putting a value on the clipboard: "Copy trace ID" | Duplicate |
| Duplicate | Making a new object from an existing one | Copy, Clone |
| Annotate | Scoring items in an annotation queue. The person doing it is an Annotator | Review, label |

## Writing labels and messages

- **Buttons:** a verb and a noun where space allows: "Delete experiment", not "Delete".
- **Counts:** name the thing: "3 traces selected", not "3 items selected" when they are traces.
- **Errors:** what failed and what to do next, in one or two sentences: "Couldn't save the rule. Check the model settings and try again." Never only "Error" or "Something went wrong".
- **Success:** the object and the past tense, with Undo where possible: "Experiment deleted".
- **Empty states:** a title that says what is missing and one action: "No test suites yet" and "Create test suite".

## Values

Use the shared formatter, never format by hand. They live in `lib/date.ts`, `lib/money.ts`, `lib/utils.ts` and `lib/feedback-scores.tsx`.

| Kind | Format | Example | Formatter |
| --- | --- | --- | --- |
| Date and time | Day, short month, year, 12-hour time | 8 Dec 2026, 4:29 PM | `formatDate` |
| Recent date | Today, Yesterday or N days ago, up to 7 days, then the full date | Yesterday, 4:29 PM | `formatRelativeDateTime` |
| Duration | Seconds, up to 3 decimals for short spans | 1.2s, 0.008s | `formatDuration` |
| Cost | Dollars, 2 decimals, rounded to the nearest cent. Under one cent shows as below a cent | $0.42, <$0.01 | `formatCost` |
| Exact cost, in tooltips | Up to 6 significant digits | $0.004213 | `formatExactCost` |
| Score | Up to 2 decimals in tables, 4 in charts, no trailing zeros | 0.83, 0.5 | `formatScoreDisplay`, `formatScoreChartValue` |
| Large number | K, M or B with 1 decimal | 12.3K | `formatNumberInK` |
| Count with a noun | Number and singular or plural noun | 1 trace, 3 traces | `formatCount` |
| Percentage | No space before %, up to 1 decimal, no trailing .0. Above zero but under 0.1% shows as <0.1%. Never rounds up to 100% | 50%, 12.5%, <0.1%, 99.9% | None yet |
| Zero | 0, with the decimals the column uses | $0.00, 0, 0s | `formatCost`. For totals and averages use `formatCostStat`: the stats API sends 0 when nothing has a price, so it shows N/A |
| Missing value | N/A, for a value that does not exist or was not computed | N/A | `formatCost` and `formatDuration` already return it |

## Statuses from the API

Never show a raw API value, such as `cancelled` or `initialized`. Map it to the label below with the function next to Badge in code. The function knows whether the value comes from a run or a check, so a check never shows Done and a run never shows Passed.

| API value | Label | Badge |
| --- | --- | --- |
| initialized, pending | Queued | StatusBadge |
| running, evaluating, processing, collecting | Running | StatusBadge |
| ready, dataset processing completed | Ready | StatusBadge |
| completed | Done | StatusBadge |
| None yet: a run that finished with some parts failed | Partly failed | StatusBadge |
| failed, error | Failed | StatusBadge |
| cancelled | Canceled | StatusBadge |
| pruned (trials) | Discarded | StatusBadge |
| passed, failed, skipped (assertions, test suite items, guardrails) | Passed, Failed, Skipped | StatusBadge |
| low, medium, high, critical | Low, Medium, High, Critical | SeverityBadge |
| enabled true, false (alerts, rules) | Enabled, Disabled | StateBadge |
| connected, disconnected, idle (agent runner) | Connected, Disconnected | StateBadge |
| added, edited, removed (unsaved item changes) | Added, Edited, Removed | ChangeBadge |

| Don't say | Say |
| --- | --- |
| Cancelled | Canceled |
| Error (as a status) | Failed |
| In progress, Evaluating | Running |
| Partially failed | Partly failed |
| New (for an unsaved change) | Added |
