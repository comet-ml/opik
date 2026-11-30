import { test, expect } from '@e2e/fixtures';
import type { AutomationRuleLogRef } from '@e2e/core/backend';
import { uuid7 } from '@e2e/core/backend';
import { buildConstantScoreMetric } from '@e2e/core/metrics';
import { AutomationLogsPage } from '@e2e/pom/automation-logs.page';

/**
 * A rule's log stream narrowed to ONE trace — the `trace_id` parameter opik#9386
 * added to `GET .../evaluators/{id}/logs` and to the `/automation-logs` page.
 *
 * It exists because a Playground metric chip with no score now links to the
 * rule's logs for the chip's own trace. Without the filter that link opens on
 * everything the rule ever logged, which on a busy rule is the wrong answer
 * presented as the right one.
 *
 * The predicate is a fresh ClickHouse `WHERE` clause over the `trace_id` marker
 * the lines already carry (`LogCriteria.markers`), and the only way to tell a
 * correct filter from one that drops the clause is a rule that logged MORE than
 * one trace. So the seed is two traces, not one — four rows in total, and the
 * filter has to return the right two of them, twice.
 *
 * ## Why this spec, when `automation-logs` is already covered
 *
 * The three specs that flip that key all read the stream UNSCOPED:
 * `online-evaluation-llm-judge-provider-failure.spec.ts` pins the whole stream
 * by exhaustion against the API, and both thread-judge specs filter for the rows
 * they expect. Every one of them seeds a single trace or thread, so none can
 * distinguish a filter from an unfiltered read — and the page half is what makes
 * that gap matter: `AutomationLogsPage` forwards its `trace_id` search parameter
 * straight to `useRulesLogsList`, so a page that ignored it would silently show
 * the whole stream under a heading that says otherwise.
 *
 * Deterministic and free: the rule's arguments cannot resolve, so the engine
 * refuses to call the evaluator at all. No LLM, no provider key, exactly two
 * rows per trace (one `INFO`, one `WARN`) and no retry.
 */

/** How long the rule's four rows may take to arrive. */
const LOG_ROW_TIMEOUT_MS = 180_000;

/** The rows one unresolvable-argument delivery writes: `Evaluating …`, then the WARN. */
const ROWS_PER_TRACE = 2;

/** A collapsed message cell shows only the first line, so the API side is reduced the same way. */
const firstLine = (message: string) => message.split('\n')[0]!.trim();

/** `level|message|traceId`, the whole of a row as both surfaces report it. */
const rowKey = (row: AutomationRuleLogRef) =>
  `${row.level}|${firstLine(row.message)}|${row.traceId ?? '<none>'}`;

test.describe(
  'Online Evaluation — a rule’s logs scoped to one trace',
  { tag: ['@t2-cuj', '@area:online-evaluation'] },
  () => {
    test.setTimeout(420_000);

    test(
      'the rule log read and the automation logs page both return only the lines about the requested trace',
      { tag: ['@cap:online-evaluation.automation-logs'] },
      async ({ page, project, backendClient, testNamespace, automationRulesCleanup }) => {
        const ruleName = `${testNamespace}-unres`;

        const ruleId = await test.step(
          'Create one python rule whose declared arguments cannot resolve',
          async () => {
            // Unresolvable on purpose: `metadata.ctx` and `output.execution_plan`
            // are sub-paths under sections the traces below do not carry, so
            // `OnlineScoringEngine.toReplacements` drops both and the engine
            // refuses to call the evaluator. That makes the row count per trace a
            // constant two — an `Evaluating …` INFO and the unresolved-arguments
            // WARN — with no LLM call, no score and no redelivery.
            return backendClient.createAutomationRule({
              projectId: project.id,
              name: ruleName,
              samplingRate: 1,
              metric: buildConstantScoreMetric(ruleName, ['ctx', 'plan']),
              arguments: { ctx: 'metadata.ctx', plan: 'output.execution_plan' },
            });
          },
        );

        await test.step('It is the project’s only rule, trace-scope, enabled and sampling everything', async () => {
          // The stream is read by exhaustion below, so a second rule on the
          // project would make the unscoped count wrong for a reason that has
          // nothing to do with the filter. Sampling below 1 would make an absent
          // row a legitimate outcome and empty every assertion here.
          const onProject = await backendClient.listAutomationRulesForProject(project.id);
          expect(
            onProject.map((rule) => rule.name),
            'exactly one rule may log against this project',
          ).toEqual([ruleName]);

          const rule = await backendClient.getAutomationRule(ruleId);
          expect(rule.type, 'the rule must score traces, not spans or threads').toBe(
            'user_defined_metric_python',
          );
          expect(rule.enabled, 'a disabled rule logs nothing at all').toBe(true);
          expect(rule.samplingRate, 'every trace must be eligible').toBe(1);
        });

        const firstTraceId = uuid7();
        const secondTraceId = uuid7();
        await test.step('Seed TWO traces, so an unfiltered read is distinguishable from a filtered one', async () => {
          // Rules first, traces second: OnlineScoringSampler binds the project's
          // rules at trace-creation time, so a trace written before its rule is
          // never offered to it.
          await backendClient.createTracesBatch({
            projectName: project.name,
            traces: [firstTraceId, secondTraceId].map((id, index) => ({
              id,
              name: `${testNamespace}-trace-${index + 1}`,
              input: { q: 'capital of France' },
              // No `metadata` block and no `execution_plan` key, so neither of
              // the rule's two declared paths can bind.
              output: { output: 'Paris' },
            })),
          });
        });

        const unscopedRows = await test.step(
          'The unscoped stream settles on both traces’ rows',
          async () => {
            let rows: AutomationRuleLogRef[] = [];
            await expect
              .poll(
                async () => {
                  rows = await backendClient.getAutomationRuleLogs(ruleId);
                  return rows.length;
                },
                {
                  message: `rows on rule '${ruleName}'s unscoped log stream for both traces`,
                  timeout: LOG_ROW_TIMEOUT_MS,
                  intervals: [2_000, 5_000],
                },
              )
              // Exact, not a lower bound: the scoped reads below are asserted to
              // be a partition of this set, which says nothing if the set itself
              // is still filling.
              .toBe(ROWS_PER_TRACE * 2);
            return rows;
          },
        );

        await test.step('Those rows really are two per trace, and about no other trace', async () => {
          // The premise every scoped read below rests on. A rule that had logged
          // both traces' rows under ONE marker would make a 2-of-4 filter look
          // correct while the filter itself was broken, so the markers are
          // asserted before they are filtered on.
          const byTrace = new Map<string, number>();
          for (const row of unscopedRows) {
            const key = row.traceId ?? '<none>';
            byTrace.set(key, (byTrace.get(key) ?? 0) + 1);
          }
          expect(
            Object.fromEntries([...byTrace].sort()),
            'the four rows are attributed two to each seeded trace, and to nothing else',
          ).toEqual(
            Object.fromEntries(
              [
                [firstTraceId, ROWS_PER_TRACE],
                [secondTraceId, ROWS_PER_TRACE],
              ].sort(),
            ),
          );
        });

        const scopedRows = new Map<string, AutomationRuleLogRef[]>();
        for (const [label, traceId, otherTraceId] of [
          ['first', firstTraceId, secondTraceId],
          ['second', secondTraceId, firstTraceId],
        ] as const) {
          await test.step(`Scoped to the ${label} trace, the API returns exactly that trace's two rows`, async () => {
            const rows = await backendClient.getAutomationRuleLogs(ruleId, { traceId });
            scopedRows.set(traceId, rows);

            // Compared against the unscoped stream's own subset rather than
            // against a hand-written expectation: that is what makes this an
            // assertion about the FILTER instead of about the message text, and
            // it catches both failure directions at once — a clause that was
            // dropped (four rows) and one that excluded too much (none).
            //
            // Positional, not set-wise. `AutomationRuleEvaluatorLogsDAO`'s
            // FIND_ALL orders by timestamp DESC on both reads, so the scoped
            // sequence must agree with the unscoped one line for line; sorting
            // both sides first would accept a filter that also reshuffled.
            expect(
              rows.map(rowKey),
              `only the ${label} trace's rows, in the order the unscoped stream reports them`,
            ).toEqual(unscopedRows.filter((row) => row.traceId === traceId).map(rowKey));

            expect(
              rows.map((row) => row.traceId),
              `no row about ${otherTraceId} may survive a filter on ${traceId}`,
            ).toEqual(Array(ROWS_PER_TRACE).fill(traceId));
          });
        }

        await test.step('Scoped to a trace the rule never logged, the API returns nothing', async () => {
          // The complement of the two reads above: a filter that matched
          // everything and one that matched the right rows for the wrong reason
          // (say, by position) both pass them, and neither passes this.
          const neverLogged = uuid7();
          expect(
            await backendClient.getAutomationRuleLogs(ruleId, { traceId: neverLogged }),
            `rule '${ruleName}' never logged ${neverLogged}, so its stream has nothing for it`,
          ).toEqual([]);
        });

        const logsPage = new AutomationLogsPage(page);

        await test.step('The page with no trace scope renders the whole stream', async () => {
          // Asserted first so the scoped render below is a narrowing of
          // something, and not a page that can only ever draw two rows.
          await logsPage.goto(ruleId);
          await logsPage.waitForReady();
          await logsPage.waitForRowCount(unscopedRows.length);
        });

        await test.step('The page scoped to the first trace renders exactly that trace’s rows', async () => {
          await logsPage.goto(ruleId, { traceId: firstTraceId });
          await logsPage.waitForReady();
          // Settle on the count before reading the DOM: waitForReady returns on
          // the first row and readRows does not retry, so a table caught
          // mid-render would be compared as if it were the whole answer.
          await logsPage.waitForRowCount(ROWS_PER_TRACE);

          const rendered = await logsPage.readRows();
          expect(
            rendered.map((row) => `${row.level}|${row.message}|${row.traceId}`),
            'every scoped API row renders, in the order the API reports it, and nothing else does',
          ).toEqual(scopedRows.get(firstTraceId)!.map(rowKey));

          expect(
            new Set(rendered.map((row) => row.traceId)),
            'every rendered line is attributed to the trace the page was scoped to',
          ).toEqual(new Set([firstTraceId]));
        });
      },
    );
  },
);
