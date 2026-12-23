## Why these principles

The best agent-ready design systems win on three things: agents work from real components rather than descriptions, every rule has a check the agent can run, and context is loaded only when a task needs it. Opik's own reviews add a fourth lesson: agents write too much text and add too much UI. These are the findings each principle rests on.

| Finding | Source | Principle it shapes |
| --- | --- | --- |
| Agents reading a live component registry reached about 95% design-system compliance; style guides pasted into the prompt reached 84% | CHI 2026 study, reported by [designsystems.one](http://designsystems.one) | 2, 7 |
| Meta's heavily tooled design system lost to plain shadcn/ui on 8 of 10 prompts in its own nightly benchmark; one failure came from a README naming a component the package does not export | [designsystems.one](http://designsystems.one) | 7, 8, 9 |
| Atlassian's MCP server and skills gave 11% fewer errors and 16% fewer tokens than no design-system context; a `DESIGN.md` file alone did worse than MCP plus skills | Atlassian | 7, 9 |
| Storybook MCP lets agents run component and accessibility tests and fix their own failures; Primer's MCP server has a review tool that flags unknown components, invalid props and hard-coded values | Storybook, Primer | 8 |
| Agents' most common design failures: excess empty space (70% of runs), data and visual mismatch (68%), misalignment (65%), overflow or clipping (54%) | FigmaEval benchmark, Nov 2026 | 4, 5 |
| Accessibility linters pass generic button labels and vague link text | [designsystems.one](http://designsystems.one) | 4 |
| Text-only agent replies cap the experience; agents need components | Shopify Engineering | 1 |
| Opik reviews, Dec 2025 to Dec 2026: design-system drift (8 reviews), unneeded text (8), missing states (7), prose where a pattern fits (6), inconsistent words (6), additions nobody asked for (5), wrong control (5) | Slack, Jira, Notion; details in the second tab of the source doc | 1, 2, 3, 4 |

## Experience principles

These apply to every Opik screen and every Ollie answer, whoever builds it. MUST rules block a merge; SHOULD rules need a reason in the PR. Numbers are starting values to tune.

### 1. Show, don't explain

**Pick the component first. Write only what the component cannot say.**

Most text removed in Opik reviews explained UI that should have explained itself, and Ollie answers default to long paragraphs.

- MUST check the pattern table before writing a sentence: rename a label instead of adding a hint, make the words the control, confirm with a toast and Undo, ask with buttons, show changes as a diff, put units in the column header and bare numbers in cells, compare in a table, show trends in a chart with a one-line takeaway.
- MUST NOT add hints, subtitles, helper text or tooltips the design does not show. Propose a better label in the PR instead.
- MUST NOT say the same thing twice on one screen (label and placeholder, toast and link, title and body).
- MUST start AI answers with one line that answers or says what changed, then the diff, chart, table or buttons; at most three sentences of prose before them.

*Check:* lint for hint and explainer components not in the spec; length limits (tooltip 12 words, any UI string 20); a judge rubric item "prose where a pattern fits".

### 2. One job, one pattern, one name

**The same job uses the same component, variant and word everywhere: in the UI, docs, SDK and MCP.**

Drift was the most frequent review finding (wrong type tokens, 16 px gaps where 8 was specified, three pill variants for one job), and mixed terms made users ask whether experiments can run on datasets.

- MUST use registry components and semantic tokens. No raw colours, sizes or hand-built markup where a component exists.
- MUST use glossary terms and display names in sentence case, never code identifiers (`llm_judge` is shown as "LLM as a Judge").
- MUST NOT create a new component or variant. Propose it, naming the job no existing one covers.

*Check:* a review tool, like Primer's, that flags unknown components, invalid props and hard-coded values; a glossary lint on UI strings.

### 3. Build what was asked, nothing more

**The spec is the scope. Anything extra is a proposal, not a change.**

Reviewers removed buttons, links and controls that were never designed, and Ollie changed the time range when asked only to sort.

- MUST build only the elements in the spec or Figma frame. List anything else under "Not in spec" in the PR.
- MUST change only what a follow-up asks, and name any other setting that had to change.
- MUST keep one primary action per view.
- MUST state uncertain choices in the PR (which component or token, and why), so reviewers know where to look.

*Check:* compare the rendered screen's element list with the spec; a required "Not in spec" section in the PR template.

### 4. Every state, every user

**A screen is done when every state works, in both themes, at every width, by keyboard and screen reader.**

Missing states came up in seven reviews, and overflow and empty space are among agents' most common failures in published benchmarks.

- MUST cover the state set: empty, loading (skeleton, not a spinner), error, partial data, long content (truncate with a tooltip), hover, focus, disabled, dark theme, and three widths.
- MUST meet WCAG 2.2 AA. Never use colour alone; give every chart a table alternative.
- MUST name controls by their action ("Delete experiment", not "Delete" or "Click here"), because automated accessibility checks miss vague labels.

*Check:* a Storybook story per state, visual tests in both themes at three widths, axe in CI, and a judge rubric item for label quality.

### 5. Numbers you can defend

**Every number shows its unit, sample and source. Every visual matches its data. Everything AI made is labelled.**

Opik's numbers decide whether a model or prompt ships. In testing, a saved widget did not match the chart Ollie drew, and a table showed 0.13 where the hover showed 0.125.

- MUST show units, sample size (n) beside every aggregate, and one precision per column.
- MUST keep null, zero and "not computed" visibly different.
- MUST mark output from Ollie, LLM judges and the optimizer with an AI label that shows model, prompt or rubric and inputs, and make it editable or reversible.
- MUST warn when a comparison is not like for like (different dataset version, judge or sample).

*Check:* lint that score components require `n` and `source`; fixture tests that assert chart values against the data.

### 6. Context travels

**Moving between trace, dataset, experiment and prompt, or between the UI and an agent, keeps the context. Nobody copies IDs.**

Users switch between the UI and Opik's MCP server, and a user told us there is no handoff between them. Ollie did not know which dashboard or trace it was opened from.

- MUST give every view a URL that restores it, and link every entity to its relatives.
- MUST offer the same data to agents under the same names ("Copy for agent", API, MCP) and show who acted: a person, Ollie or an external agent.
- MUST pass page context to Ollie and ask at most one clarifying question, with options as buttons.

*Check:* URL round-trip tests per view; a screen, API and MCP parity list reviewed each release.

## System principles

These say how the design system is built and run so agents follow it. They are owned by the design-system team (the Oort work), not applied screen by screen.

### 7. The code is the spec

**Agents learn from real components, tokens and examples, served from one structured source. A doc that disagrees with the code is a bug.**

Agents reading a live component registry beat agents reading a pasted style guide, and Meta's benchmark caught agents using a component that existed only in a README.

- MUST keep one source beside the code: each component's job, when to use it and when not to, props, states and accessibility needs. Generate the docs site, MCP answers, skills and any `DESIGN.md` from it.
- MUST document intent, not only appearance ("Use for comparing two experiments; not for a single score").
- MUST fail CI when docs or skills name a component, prop or token the package does not export.
- SHOULD keep 3 to 5 reviewed gold screens per area (trace, experiment, dashboard, empty state) as the examples agents copy.

*Check:* a CI parity check between the source, the docs and the package's exports.

### 8. Every rule has a check

**A rule that no check enforces is a suggestion. Agents run the checks themselves and fix what fails before a person looks.**

Storybook and Primer both give agents a way to test and review their own output, and design-system teams now treat evals the way engineers treat tests.

- MUST pair every MUST rule with a mechanical check (lint, type, test, visual diff) or a judgment check (an LLM judge scoring screenshots against a written rubric).
- MUST expose the checks to agents as a command or MCP tool, so an agent reviews its own work before opening a PR.
- MUST run the checks on every agent PR, and track the share of agent PRs that pass design review with only minor notes.
- SHOULD run a nightly benchmark: fixed prompts, a fresh agent, Opik's system against a plain baseline, traced and scored in Opik, losses published.

*Check:* a coverage report listing rules with no check.

### 9. Load only what the task needs

**Keep always-loaded context small. Load skills and lookups when the task calls for them.**

Always-loaded agent files are paid for on every turn, a `DESIGN.md` file alone did worse than MCP plus skills, and Claude Code reads `CLAUDE.md`, not `AGENTS.md`, unless it is imported.

- MUST keep the always-loaded frontend file short (around 100 lines as a starting budget): the non-negotiables and pointers.
- MUST split skills by task: new table view, empty state, AI feature, UI copy, chart.
- MUST answer lookups live through MCP: component for a job, token by intent, pattern for a situation, glossary term.

*Check:* tokens and tool calls per task in the nightly benchmark.

## When principles conflict

Agents need a tie-break, or they follow whichever rule they read last. Higher wins:

1. **Every state, every user** and **Numbers you can defend**: never traded for speed, density or looks.
2. **One job, one pattern, one name**: consistency beats a locally better idea; propose the idea to the system.
3. **Show, don't explain** and **Build what was asked**: when unsure whether to add something (text, a control, a variant), leave it out and mention it in the PR.
4. **Context travels**.

The system principles (7 to 9) do not compete with these; they decide how the rules reach agents.

## Sources

- [designsystems.one: Agent files for design systems](https://www.designsystems.one/ai-ready/agent-files) (Meta's nightly benchmark, CHI 2026 compliance figures, context tiers)
- [Your design system's real job in 2026 is catching the AI](https://nurxmedov.substack.com/p/your-design-systems-real-job-in-2026)
- [FigmaEval: A Benchmark for Evaluating AI Agents in Professional UI Design](https://arxiv.org/html/2611.32321v1)
- [Atlassian: Teaching AI to speak our design language](https://www.atlassian.com/blog/ai-at-work/teaching-ai-to-speak-our-design-language)
- [1Password: Agent-driven design system](https://1password.com/blog/agent-driven-design-system)
- [Storybook MCP](https://storybook.js.org/blog/storybook-mcp-sneak-peek/) and [component manifests](https://storybook.js.org/docs/ai/manifests)
- [Primer MCP server](https://primer.style/product/getting-started/foundations/mcp) and [Primer Brand MCP review tool](https://primer.style/brand/introduction/mcp/)
- [PatternFly MCP](https://www.patternfly.org/ai/patternfly-mcp)
- [Google Labs DESIGN.md spec](https://blog.google/innovation-and-ai/models-and-research/google-labs/stitch-design-md/)
- [Shopify Engineering: MCP UI, breaking the text wall](https://shopify.engineering/mcp-ui-breaking-the-text-wall)
- [Carbon for AI](https://carbondesignsystem.com/guidelines/carbon-for-ai/) and [Microsoft HAX guidelines](https://www.microsoft.com/en-us/haxtoolkit/ai-guidelines/)
- Opik internal: design-review threads in Slack, Jira tickets and Notion reviews listed in the second tab of the source doc
