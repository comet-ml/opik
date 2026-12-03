import { test, expect } from '@e2e/fixtures';
import type { OtelSpanTypeSpansRef, OtelSpanTypeVector } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';

/**
 * What an OTLP span's `opik.span_type` attribute does to the type the span is
 * stored as, and that the attribute itself never reaches the span (OPIK-9428 /
 * opik#9962).
 *
 * `OpenTelemetryMapper` infers a span's type from the attributes it walks —
 * `gen_ai.request.model` and `gen_ai.system` both carry
 * `spanType(SpanType.llm)` — and opik#9962 lets a producer override that
 * inference with one attribute, resolved through `SpanType.fromString` after a
 * `strip()` and compared with `equalsIgnoreCase`. The attribute is also added
 * to `GeneralMappingRules` with outcome `DROP`, so it must not be stored.
 *
 * ## Why it is worth a spec
 *
 * Nothing in the estate has ever sent this attribute, and the only span-type
 * assertion anywhere is `payload.type === 'llm'` at the API in
 * `claude-code-otel-cache-write-rate.spec.ts` — the INFERRED path, and never on
 * a surface. Span type is not cosmetic: it decides the badge and icon the trace
 * panel draws, and it is the field the Logs spans-view Type quick-filter
 * filters on. An override resolved wrongly mis-files spans in everyone's
 * traces, and an override that leaked into `input` or `metadata` puts a
 * protocol detail in front of a user as if the producer had sent it.
 *
 * ## The seven vectors
 *
 * Every span of the export carries the same model, provider and usage, so the
 * inferred type is `llm` for all seven and each answer is attributable to its
 * `opik.span_type` alone:
 *
 *  - `tool`, `TOOL`, ` ToOl ` — three spellings that must all resolve to
 *    **tool**. Case folding and the `strip()` are independent, and each is a
 *    spelling a real instrumentation emits.
 *  - `guardrail` — a member of the enum like any other, and the one the Type
 *    quick-filter does not always offer (it is gated on the guardrails
 *    toggle). A build resolving the override against the filter's option list
 *    rather than the enum stores this one wrong.
 *  - a value outside the enum, a blank value, and no attribute at all — all
 *    three must keep the inferred **llm**, for three different reasons.
 *    Reading `general` instead would mean the override had cleared the
 *    inferred type on its way to deciding not to change it.
 *
 * ## Why a new capability key
 *
 * `traces.otel-project-routing` is the only existing key about this endpoint's
 * attribute mapping, and it is about ROUTING — which project an export's spans
 * land in. It is still `covered: false`, carrying opik#9036's question, and
 * taking it over would answer a different one. `span-model-cost-tokens` reaches
 * the same endpoint but is about server-side PRICE resolution and already reads
 * `covered: true`. Neither names the span's TYPE, so
 * `traces.otel-span-type-override` is proposed instead of stretching one.
 *
 * The UI test carries the same key: it reads the same stored answer back
 * through the Type column and the Type filter, rather than claiming a surface
 * of its own.
 *
 * ## Deterministic
 *
 * One OTLP export, no provider key, no LLM, no wall-clock dependence. The seed
 * reads every span back before the spec starts, so nothing here races
 * ingestion.
 *
 * ## Not covered
 *
 * `opik.span_type` at the RESOURCE level, which is a different branch of the
 * mapper (and which `isCopiedResourceAttribute` excludes from metadata under
 * the `opik.` prefix rule — see `traces.otel-resource-attributes`); and the
 * trace panel's own type BADGE, which renders from the same field but through
 * `BaseTraceDataTypeIcon` and has no stable handle today.
 */

/** The vector seeded under `key`, asserted present before it is used. */
function vectorFor(seed: OtelSpanTypeSpansRef, key: string): OtelSpanTypeVector {
  const vector = seed.vectors.find((v) => v.key === key);
  expect(vector, `the fixture must seed a '${key}' vector`).toBeDefined();
  return vector!;
}

/** What the Type column renders for each stored type — `SPAN_TYPE_LABELS_MAP`. */
const TYPE_LABEL: Record<OtelSpanTypeVector['expectedType'], string> = {
  llm: 'LLM call',
  tool: 'Tool',
  guardrail: 'Guardrail',
  general: 'General',
};

test.describe('OTLP span type override — CUJ', { tag: ['@t2-cuj', '@area:traces'] }, () => {
  /** A seven-span OTLP export, read back by the fixture before anything runs. */
  test.slow();

  test(
    'opik.span_type overrides the inferred type, case-insensitively and after a strip',
    { tag: ['@cap:traces.otel-span-type-override'] },
    async ({ otelSpanTypeSpans }) => {
      // No page: this is a claim about what the ingestion endpoint stored, and
      // opening a browser would add a rendering failure mode to it. The UI
      // test below reads the same field through the page.
      await test.step('Every span sent the same inference inputs (seed shape)', async () => {
        // The precondition the whole set rests on. If the overriding spans had
        // not also reported a model, "the override won" would be
        // indistinguishable from "the inference never ran" — and `general`,
        // the builder's default, is what a span with no recognised attributes
        // is typed.
        for (const vector of otelSpanTypeSpans.vectors) {
          const span = otelSpanTypeSpans.spansByKey[vector.key];
          expect(
            span.model,
            `the '${vector.key}' span reports the model every vector sends, so its type is ` +
              'attributable to opik.span_type alone',
          ).toBe(otelSpanTypeSpans.model);
        }
      });

      await test.step('The three tool spellings all resolved to tool', async () => {
        for (const key of ['lower-tool', 'upper-tool', 'padded-mixed-tool']) {
          const vector = vectorFor(otelSpanTypeSpans, key);
          expect(
            otelSpanTypeSpans.spansByKey[key].type,
            `${key} — ${vector.workings}`,
          ).toBe('tool');
        }
      });

      await test.step('guardrail resolved to guardrail, not to the nearest offered filter option', async () => {
        const vector = vectorFor(otelSpanTypeSpans, 'guardrail');
        expect(
          otelSpanTypeSpans.spansByKey[vector.key].type,
          `guardrail — ${vector.workings}`,
        ).toBe('guardrail');
      });

      await test.step('An unresolvable override leaves the inferred llm standing', async () => {
        // Three spans, three reasons, one expected answer — and `llm` rather
        // than `general` is the claim. `general` would mean the override had
        // reset the type before failing to replace it.
        for (const key of ['bogus', 'blank', 'absent']) {
          const vector = vectorFor(otelSpanTypeSpans, key);
          expect(
            otelSpanTypeSpans.spansByKey[key].type,
            `${key} — ${vector.workings}`,
          ).toBe('llm');
        }
      });

      await test.step('The set as a whole discriminates', async () => {
        // A build that typed every span the same way would satisfy some of the
        // steps above and none of this one. Asserted as the exact multiset of
        // types the export must have produced, keyed by vector, so a build
        // that applied the FIRST span's override to the whole batch fails here
        // even though each individual lookup above would have found a type.
        const observed = Object.fromEntries(
          otelSpanTypeSpans.vectors.map((v) => [v.key, otelSpanTypeSpans.spansByKey[v.key].type]),
        );
        expect(
          observed,
          'one export, seven spans, each typed from its own opik.span_type',
        ).toEqual(
          Object.fromEntries(otelSpanTypeSpans.vectors.map((v) => [v.key, v.expectedType])),
        );
      });
    },
  );

  test(
    'the attribute itself is dropped from the span rather than stored',
    { tag: ['@cap:traces.otel-span-type-override'] },
    async ({ otelSpanTypeSpans }) => {
      await test.step('No span carries the attribute key in its input or its metadata', async () => {
        // The `DROP` rule opik#9962 adds. Without it the attribute falls
        // through to the metadata bucket and a user opening the span sees
        // `opik.span_type: tool` beside the type it already produced — a
        // protocol detail presented as something the producer sent.
        //
        // Asserted over the SERIALISED sections rather than over top-level
        // keys: `extractToJsonColumn` can nest an attribute under a prefix, so
        // a build that stored it one level down would pass a key check while
        // still showing it to the user. Both the dotted attribute name and the
        // bare `span_type` suffix are searched, since the rules are free to
        // strip a recognised prefix on the way through.
        for (const vector of otelSpanTypeSpans.vectors) {
          const span = otelSpanTypeSpans.spansByKey[vector.key];
          for (const [section, value] of [
            ['input', span.input],
            ['metadata', span.metadata],
          ] as const) {
            const serialised = JSON.stringify(value ?? null);
            expect(
              serialised,
              `the '${vector.key}' span's ${section} must not mention ` +
                `${otelSpanTypeSpans.attributeKey} — it is a DROP rule, and a span that stored ` +
                'it shows a protocol detail to the user',
            ).not.toContain(otelSpanTypeSpans.attributeKey);
            expect(
              serialised,
              `the '${vector.key}' span's ${section} must not mention a bare span_type either, ` +
                'in case a prefix was stripped on the way through',
            ).not.toContain('span_type');
          }
        }
      });

      await test.step('The sections it was dropped from are not simply empty', async () => {
        // What makes the absences above mean something. The export carries
        // `gen_ai.usage.*`, `gen_ai.request.model` and `gen_ai.system`, so a
        // build that stored NO attributes at all would satisfy fourteen
        // absence checks — and would also have stored no usage, which is
        // asserted here as the positive control.
        for (const vector of otelSpanTypeSpans.vectors) {
          const span = otelSpanTypeSpans.spansByKey[vector.key];
          expect(
            span.usage,
            `the '${vector.key}' span stored the usage the export sent, so "the attribute is ` +
              'absent" is not explained by an export that stored nothing',
          ).not.toBeNull();
          expect(
            Object.keys(span.usage ?? {}),
            `the '${vector.key}' span's usage carries counts`,
          ).not.toHaveLength(0);
        }
      });
    },
  );

  test(
    'the Logs Spans Type column renders the overridden types, and the Type filter selects them',
    { tag: ['@cap:traces.otel-span-type-override'] },
    async ({ otelSpanTypeSpans, backendClient, page }) => {
      const logs = new LogsPage(page);
      const toolVectors = otelSpanTypeSpans.vectors.filter((v) => v.expectedType === 'tool');

      await test.step('The server really stored the seven types before the page is read for them', async () => {
        // Re-read here rather than trusted from the fixture's own snapshot: a
        // UI assertion over a seed that never landed as expected is a test
        // that cannot fail, and this is the read that says a failure below is
        // the page's rather than the export's.
        const stored = await backendClient.listTrackedSpans({
          projectId: otelSpanTypeSpans.projectId,
        });
        const byName = new Map(stored.map((span) => [span.name, span]));
        for (const vector of otelSpanTypeSpans.vectors) {
          expect(
            byName.get(vector.name)?.type,
            `the '${vector.key}' span is stored as ${vector.expectedType} — ${vector.workings}`,
          ).toBe(vector.expectedType);
        }
      });

      await test.step('Open Logs in its Spans view over the window the export was written in', async () => {
        await logs.gotoSpans(otelSpanTypeSpans.projectId, {
          timeRange: otelSpanTypeSpans.timeRangePreset,
          size: 100,
        });
        await expect(
          logs.metricsCardValue('count'),
          'the Spans count card resolves to the seven exported spans',
        ).toHaveText(String(otelSpanTypeSpans.vectors.length), { timeout: 60_000 });
      });

      await test.step('The table renders exactly the seven exported spans', async () => {
        const rendered = await logs.readRowIdsOnPage();
        expect(
          [...rendered].sort(),
          'the Spans table lists the exported spans and nothing else',
        ).toEqual(
          otelSpanTypeSpans.vectors
            .map((v) => otelSpanTypeSpans.spansByKey[v.key].id)
            .sort(),
        );
      });

      await test.step('Each row names its own type', async () => {
        // The label, not the stored value: "LLM call" and "Tool" are what a
        // user reads, and `SPAN_TYPE_LABELS_MAP` is where the two diverge —
        // `llm` renders as "LLM call", which no assertion on the raw field
        // would catch being wrong. Matched exactly, so "Tool" cannot pass for
        // a cell that also rendered something else.
        for (const vector of otelSpanTypeSpans.vectors) {
          const cell = logs.spanTypeCell(otelSpanTypeSpans.spansByKey[vector.key].id);
          await expect(
            cell,
            `exactly one Type cell for the '${vector.key}' span`,
          ).toHaveCount(1);
          await expect(
            cell.getByText(TYPE_LABEL[vector.expectedType], { exact: true }),
            `the '${vector.key}' row reads "${TYPE_LABEL[vector.expectedType]}" — ` +
              vector.workings,
          ).toHaveCount(1);
        }
      });

      await test.step("The Type quick filter's Tool option narrows to exactly the overridden spans", async () => {
        // The gesture the type is load-bearing for beyond rendering. Asserted
        // as the exact id SET of the remaining rows, never as a count: three
        // rows is also what a filter that kept the wrong three would show,
        // and the overridden spans are precisely the ones a user filtering
        // for tools is looking for.
        expect(
          toolVectors,
          'three of the seven vectors override to tool, so the filter has three rows to keep ' +
            'and four to drop',
        ).toHaveLength(3);
        // Addressed by its LABEL rather than by a chip id: of the five chip
        // kinds only Boolean and QueryBuilder stamp a `data-testid`, so the
        // Type chip carries none at all — see `singleSelectFilterChip`.
        await logs.applySingleSelectFilter('Type', TYPE_LABEL.tool);

        // Settle on the filter the TABLE received, not on the menu having
        // closed. The chip writes the param with `replaceIn`, so there is no
        // navigation to await, and reading the rows straight after the click
        // reads the UNFILTERED table — which is a passing-looking seven rows
        // against an expected three. The wire shape is asserted while we are
        // here: `type` is a category field compared with `=`, and a filter that
        // arrived as a `contains` over the LABEL would narrow to nothing.
        const spanFilters = await logs.waitForUrlFilters('spans', (f) => f.length === 1);
        expect(spanFilters[0], 'the filter the Spans table received').toMatchObject({
          field: 'type',
          operator: '=',
          value: 'tool',
        });
        // Through `waitForSpanRowCount` rather than a bare `toHaveCount`: the
        // Spans listing is rate limited per workspace, and a read shed with a
        // 429 leaves this table painted empty with nothing to refetch it — the
        // shape this step failed in on staging for 2.4.5 under two workers. The
        // helper reloads ONLY on an empty table (the filter lives in the URL,
        // so the reload re-issues the same filtered read) and rethrows at once
        // on a wrong non-zero count, which is the disagreement this asserts.
        await logs.waitForSpanRowCount(toolVectors.length, {
          message:
            'the filtered table has settled on three rows before their ids are read — the row ' +
            'locator is shared by all three Logs tabs, see its own comment',
        });

        const rendered = await logs.readRowIdsOnPage();
        expect(
          [...rendered].sort(),
          'the Tool filter keeps the three overridden spans and drops the four typed llm',
        ).toEqual(toolVectors.map((v) => otelSpanTypeSpans.spansByKey[v.key].id).sort());
      });
    },
  );
});
