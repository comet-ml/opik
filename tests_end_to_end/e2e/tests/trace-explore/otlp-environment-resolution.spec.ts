import { test, expect, ENVIRONMENT_MAX_LENGTH } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';

/**
 * An OTLP span's `environment` resolves in precedence order, the trace it mints
 * inherits it, and the resolved value reaches the Logs Environment selector
 * (opik#9905 · OPIK-9426).
 *
 * ## Why this is not a second copy of the environment-filter specs
 *
 * `threads.environment-filter`'s two specs
 * (`threads-environment-filter.spec.ts`, `thread-search-environment-bound.spec.ts`)
 * seed `environment` as a LITERAL FIELD through the SDK. That write never runs
 * `OpenTelemetryMapper`, so no spec in the estate has ever sent a span carrying
 * either environment attribute — the mapping, its precedence and its length
 * guard had no e2e exercise at all. `OpenTelemetryResourceTest` covers the
 * resolution at the unit level; what it cannot cover is the selector a user
 * actually reads.
 *
 * That selector is the point. An environment that resolves on the backend but
 * never appears in the dropdown is a dead filter nobody can reach, and the
 * failure is silent in both directions: the rows are all still there, and the
 * control simply never offers the name.
 *
 * ## What makes each half able to fail
 *
 * **The resolution.** Three recognised keys, so each is sent alone (a build
 * that dropped one would otherwise hide behind the others) and then all three
 * on one span with three DISTINCT values, which is the only shape that can say
 * which won. `spanBeatsResource` sends the same key at both levels, again with
 * distinct values, because span and resource are different branches of the
 * mapper and can regress apart.
 *
 * **The refused values.** Asserting only that the winner is right passes on a
 * build that stored the winner and ALSO registered the losers — a dropdown
 * offering names no row carries. So every value that lost is asserted absent
 * from the registry and from the selector, after the winners have settled so an
 * empty registry cannot pass it.
 *
 * **The length guard.** One character past the limit, and the interesting
 * answer is the EMPTY STRING. Stored-and-truncated and refused-and-left-unset
 * are both plausible readings of "skipped", and only one is what the PR says it
 * does; a truncated value is a non-empty string, so an assertion for `''`
 * separates them where a falsy check would not.
 *
 * **The trace's inheritance.** Each case is its own export with its own OTLP
 * trace id, so the service mints one trace per case — which is what makes "the
 * trace took its root span's value rather than `default`" a question rather
 * than a restatement of the span assertion.
 *
 * ## Not claimed
 *
 * **`traces.filter-traces` and `threads.environment-filter`.** Neither is
 * touched. This spec drives the shared `EnvironmentFilterSelect` on the Traces
 * tab to ask whether an OTLP-resolved value reaches it; the Threads tab's
 * filter, its count card and the `is_empty`/"Untagged" branch belong to
 * `threads.environment-filter` and stay uncovered by this.
 *
 * **The Spans tab.** It shares the `environment` param with Traces through the
 * same `useLogsEnvironment` hook, so a third copy would add no question.
 *
 * **`deployment.environment*` not leaking into span input.** Only
 * `opik.environment` is consumed by the mapper; the two `deployment.*` keys are
 * left on the span's `input` by design, which this spec pins below rather than
 * asserting away.
 */
test.describe(
  'Logs — OTLP span environment resolution',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      'OTLP environment attributes resolve in precedence order onto the span and its trace',
      { tag: ['@cap:traces.otlp-environment-resolution'] },
      async ({ otlpEnvironmentSpans, backendClient }) => {
        const seed = otlpEnvironmentSpans;

        await test.step('Each recognised key resolves on its own', async () => {
          // The three single-key cases, compared as a map so one wrong key does
          // not hide the other two. The fixture already polled these to
          // readability; here they are asserted as the claim rather than as a
          // precondition.
          const read = Object.fromEntries(
            await Promise.all(
              (['spanOnly', 'deploymentName', 'deploymentLegacy'] as const).map(
                async (name) => [
                  name,
                  await backendClient.readEntityEnvironment({
                    kind: 'span',
                    id: seed.spanIdOf[name],
                  }),
                ],
              ),
            ),
          );
          expect(read, 'opik.environment, deployment.environment.name and the deprecated '
            + 'deployment.environment each resolve when sent alone').toEqual({
            spanOnly: seed.environmentOf.spanOnly,
            deploymentName: seed.environmentOf.deploymentName,
            deploymentLegacy: seed.environmentOf.deploymentLegacy,
          });
        });

        await test.step('opik.environment wins over both deployment keys', async () => {
          expect(
            await backendClient.readEntityEnvironment({
              kind: 'span',
              id: seed.spanIdOf.precedence,
            }),
            'a span carrying all three keys with distinct values keeps opik.environment',
          ).toBe(seed.environmentOf.precedence);
        });

        await test.step('A span attribute wins over the same resource attribute', async () => {
          expect(
            await backendClient.readEntityEnvironment({
              kind: 'span',
              id: seed.spanIdOf.spanBeatsResource,
            }),
            "the span's own opik.environment beats the resource's",
          ).toBe(seed.environmentOf.spanBeatsResource);
        });

        await test.step('A resource attribute alone still resolves', async () => {
          expect(
            await backendClient.readEntityEnvironment({
              kind: 'span',
              id: seed.spanIdOf.resourceOnly,
            }),
            'opik.environment on the resource resolves with no span attribute present',
          ).toBe(seed.environmentOf.resourceOnly);
        });

        await test.step(
          `An environment over ${ENVIRONMENT_MAX_LENGTH} characters is left unset, not truncated`,
          async () => {
            const stored = await backendClient.readEntityEnvironment({
              kind: 'span',
              id: seed.spanIdOf.overLong,
            });
            // The empty string specifically. `null` would mean the response
            // carried no `environment` field at all, and any non-empty string
            // would mean the value was stored — truncated or whole.
            expect(
              stored,
              'the over-long value is refused outright, leaving the field present and empty',
            ).toBe('');
            expect(
              stored,
              'and it is certainly not a truncated prefix of what was sent',
            ).not.toBe('e'.repeat(ENVIRONMENT_MAX_LENGTH));
          },
        );

        await test.step('Every trace took its root span\'s environment', async () => {
          const read = Object.fromEntries(
            await Promise.all(
              seed.cases.map(async (entry) => [
                entry.case,
                await backendClient.readEntityEnvironment({ kind: 'trace', id: entry.traceId }),
              ]),
            ),
          );
          expect(
            read,
            "each minted trace carries its root span's environment rather than 'default'",
          ).toEqual(
            Object.fromEntries(seed.cases.map((entry) => [entry.case, entry.expectedEnvironment])),
          );
        });

        await test.step('opik.environment is consumed, not left on the span input', async () => {
          // Only `opik.environment` is stripped. The two `deployment.*` keys
          // stay on the input by design, and are pinned here so a change in
          // either direction is visible rather than silently absorbed.
          const precedence = seed.cases.find((entry) => entry.case === 'precedence');
          expect(precedence, 'the precedence case is in the seed').toBeDefined();

          const consumed = await backendClient.getSpanPayload(precedence!.spanId);
          expect(consumed, 'the precedence span is readable').not.toBeNull();

          // Compared against what the export actually SENT, minus the one key
          // the mapper consumes. That makes this a statement about the mapper
          // rather than about how the fixture spells its values, and it fails
          // both ways: a leaked `opik.environment` adds a key, and a mapper that
          // started eating the deployment keys removes one.
          const sent = { ...precedence!.spanAttributes };
          delete sent['opik.environment'];
          expect(
            consumed!.input ?? {},
            'the stored input is exactly the sent span attributes less opik.environment',
          ).toEqual(sent);
          expect(
            Object.keys(sent),
            'and that leaves the two deployment keys, so the comparison is not against {}',
          ).toHaveLength(2);
        });

        await test.step('No refused value reached the workspace registry', async () => {
          const known = (await backendClient.listEnvironments()).map((e) => e.name);
          for (const value of seed.refusedEnvironments) {
            expect(
              known,
              `'${value.slice(0, 40)}' lost the resolution, so no environment was registered for it`,
            ).not.toContain(value);
          }
          // The positive control in the same breath: the registry is populated,
          // so "contains none of the losers" is not merely "contains nothing".
          for (const value of seed.registeredEnvironments) {
            expect(known, `'${value}' won its resolution and is registered`).toContain(value);
          }
        });
      },
    );

    test(
      'The Logs Environment selector offers each OTLP-resolved value and filters traces by it',
      { tag: ['@cap:traces.otlp-environment-resolution'] },
      async ({ otlpEnvironmentSpans, page }) => {
        const seed = otlpEnvironmentSpans;
        const logs = new LogsPage(page);

        await test.step('Open the project\'s Traces tab', async () => {
          await logs.gotoTraces(seed.projectId, { timeRange: seed.timeRangePreset });
          await logs.waitForReady();
          expect(await logs.activeLogsTab(), 'the Traces tab is the one on screen').toBe('traces');
          expect(
            logs.currentEnvironmentParam(),
            'the page opens with no environment selected',
          ).toBeNull();
        });

        await test.step('The selector offers every resolved value and no refused one', async () => {
          const offered = await logs.readOfferedEnvironments('All environments');
          // The registry is workspace-scoped and shared with every other run, so
          // this is a containment assertion rather than an exact set — another
          // run's environment appearing here is not this spec's failure. What
          // would be: one of ours missing, which is the dead-filter case.
          for (const value of seed.registeredEnvironments) {
            expect(
              offered,
              `the dropdown offers '${value}', which an OTLP span resolved`,
            ).toContain(value);
          }
          for (const value of seed.refusedEnvironments) {
            expect(
              offered,
              `the dropdown does not offer '${value.slice(0, 40)}', which lost its resolution`,
            ).not.toContain(value);
          }
        });

        // Each resolved environment holds exactly one trace, so selecting it
        // must leave exactly that trace's row. Walked over every case rather
        // than one: the per-key branches are what regress apart, and a single
        // spot-check would pass with two of the three keys unmapped.
        const filterable = seed.cases.filter((entry) => entry.expectedEnvironment !== '');
        let currentLabel = 'All environments';
        for (const entry of filterable) {
          await test.step(
            `Filtering by '${entry.expectedEnvironment}' leaves only the ${entry.case} trace`,
            async () => {
              await logs.selectEnvironment(currentLabel, entry.expectedEnvironment);
              currentLabel = entry.expectedEnvironment;

              expect(
                logs.currentEnvironmentParam(),
                'the selection is carried in the shared environment param',
              ).toBe(entry.expectedEnvironment);

              // Polled on the row IDENTITIES, not on their count.
              // `selectEnvironment` resolves once the param is set, which means
              // the refetch went OUT and not that it came back — and every
              // environment here holds exactly one trace, so a poll on the count
              // is satisfied the instant it runs by the PREVIOUS environment's
              // single row. The ids are the only thing that distinguishes "the
              // table narrowed to mine" from "the table never refetched".
              //
              // Polled to the whole expected list rather than to "mine is in
              // it": a filter that narrowed to the right row while also keeping
              // another environment's is the regression this exists to catch,
              // and it would satisfy a containment check forever.
              await expect
                .poll(() => logs.readRowIdsOnPage(), {
                  message: `exactly the one trace tagged '${entry.expectedEnvironment}' is listed`,
                  timeout: 60_000,
                })
                .toEqual([entry.traceId]);

              // The footer is computed by its own query rather than counted off
              // the rows, so it is asserted separately — a population that
              // disagreed with a correctly narrowed table is its own defect.
              await expect
                .poll(() => logs.readPaginationTotal(), {
                  message: 'the footer population agrees with the narrowed rows',
                  timeout: 60_000,
                })
                .toBe(1);
            },
          );
        }

        await test.step(
          'The over-long case left a trace the selector can never reach by name',
          async () => {
            // The other side of the length guard, and the reason it belongs in
            // the UI leg at all: the trace EXISTS and is listed unfiltered, it
            // simply carries no environment — so it is reachable with the filter
            // cleared and under none of the names offered. A build that stored a
            // truncated value would put it under a name in the list above, and
            // the containment assertion there would have failed on it.
            await logs.selectEnvironment(currentLabel, seed.environmentOf.spanOnly);
            // Again by identity, for the same reason as the loop above.
            await expect
              .poll(() => logs.readRowIdsOnPage(), {
                message: 'the table narrows to the single spanOnly trace',
                timeout: 60_000,
              })
              .toEqual([seed.traceIdOf.spanOnly]);
            expect(
              await logs.readRowIdsOnPage(),
              'the unset trace is absent from a named environment',
            ).not.toContain(seed.traceIdOf.overLong);

            // Cleared explicitly, not by re-navigating: the selection lives in a
            // per-project localStorage memory as well as the URL, so a fresh
            // `goto` restores it. "All environments" is the only way back.
            await logs.clearEnvironment(seed.environmentOf.spanOnly);
            expect(
              logs.currentEnvironmentParam(),
              'clearing drops the param rather than setting a sentinel value',
            ).toBeNull();
            await expect
              .poll(() => logs.readRowIdsOnPage().then((ids) => ids.slice().sort()), {
                message: 'the unfiltered table shows every seeded trace again',
                timeout: 60_000,
              })
              .toEqual(seed.cases.map((entry) => entry.traceId).sort());
            // The point of the step: the over-long value left the trace with no
            // environment at all, so it is listed here and under none of the
            // names the selector offers. A build that had stored a truncated
            // value would instead have put it under one of those names, which
            // the exact-list assertions in the loop above would have failed on.
            expect(
              await logs.readRowIdsOnPage(),
              'with no environment selected the unset trace is listed with the rest',
            ).toContain(seed.traceIdOf.overLong);
          },
        );
      },
    );
  },
);
