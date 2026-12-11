import { test, expect } from '@e2e/fixtures';
import { uuid7 } from '@e2e/core/backend';
import { LogsPage } from '@e2e/pom/logs.page';
import { createHash } from 'node:crypto';

/**
 * Large payloads written through the BATCH endpoints survive the now-unconditional
 * streamed-payload path (opik#9801 / OPIK-9233).
 *
 * 9801 removed the `streamPayloads` toggle and the buffered insert path behind
 * it: every trace and span payload is now written from the node, and the bulk
 * rows are streamed into the request body. There is no flag left to switch back
 * with, and `clientMaxOpenConnections` doubled to 20 at the same time. This is
 * the default write path for all data on every deployment.
 *
 * `span-large-payload-round-trip.spec.ts` already pins the SINGLE-ROW streamed
 * path at ~1 MiB per field, byte-identical by SHA-256. The ten specs that drive
 * `/traces/batch` and `/spans/batch` all use small payloads, so the batch path
 * AT SIZE — the dimension 9801 rewrote — is what the release-coverage read calls
 * out as uncovered, and it is the path the SDK itself uses for everything it
 * logs.
 *
 * The failure mode is why it matters: a streamed bulk write that truncates or
 * blanks a payload answers 2xx. The row stays listed, the panel still opens, and
 * only the content has quietly gone.
 *
 * Shape and size deliberately mirror the single-row spec: ~1 MiB per field from
 * a fixed block so the payload is identical every run, compared by LENGTH and
 * SHA-256 rather than with `toEqual` (a megabyte-wide structural diff is
 * unreadable; a hash names "the bytes changed" in one line), and a per-field
 * marker as the FIRST key so a payload that landed in the wrong field is told
 * apart from one that was truncated. 1 MiB is comfortably into the streamed path
 * and far below the sizes `online-evaluation-oversized-payload.spec.ts` measured
 * as degrading a shared deployment — this spec runs on shared staging, so the
 * `max_query_size` case stays with the PR's own Java tests. The 2.4.12
 * exploration drove exactly this shape by hand at 1 MiB.
 *
 * Read-after-write is polled, never read once: the 2.2.116 exploration saw a
 * `GET /spans/{id}` 404 ~250 ms after its own 201 and a tag PATCH take >700 ms
 * to show, both resolving on retry with the payload correct every time.
 */

/** ~1 MiB per field, from a fixed block so the payload is identical every run. */
const BLOCK = 'cuj-batch-payload-block-0123456789abcdef-';
const FILLER_BYTES = 1024 * 1024;
const FILLER = BLOCK.repeat(Math.ceil(FILLER_BYTES / BLOCK.length)).slice(0, FILLER_BYTES);

const sha256 = (value: string): string => createHash('sha256').update(value).digest('hex');

/**
 * One payload field: a marker naming the entity and field it belongs in, then
 * the filler.
 *
 * The marker is the FIRST key so it survives both forms of shortening the read
 * paths apply — the backend's ~10 KB slim copy and `PrettyCell`'s own 10,000
 * character cut — and so the trace panel's data viewer paints it in the first
 * chunk it renders. A marker under a megabyte of filler may never enter the DOM
 * at all.
 */
const field = (marker: string) => ({ marker, filler: FILLER });

const PAYLOAD_FIELDS = ['input', 'output', 'metadata'] as const;
type PayloadField = (typeof PAYLOAD_FIELDS)[number];

/**
 * The slim copies `truncate=true` returns are ~10 KB, which is what makes the
 * truncated read assertable as a RANGE: non-empty, and far smaller than the
 * megabyte it was cut from. An exact size would pin an implementation detail.
 */
const SLIM_CEILING_BYTES = 64 * 1024;

test.describe(
  'Trace & span batch large payload writes — CUJ',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      'a megabyte per field survives /traces/batch and /spans/batch, and a tag-only update on a batch-written span',
      {
        tag: ['@cap:traces.update-span-api', '@cap:traces.open-trace-panel'],
      },
      async ({
        project,
        backendClient,
        registerProjectTracesCleanup,
        testNamespace,
        page,
      }) => {
        test.setTimeout(900_000);
        // The batch writes below are the subject of this test, so they belong in
        // the test body rather than in a seed fixture — but traces do not
        // cascade with `deleteProject`, so the register-callback cleanup fixture
        // is what keeps them from being left behind when an assertion throws.
        registerProjectTracesCleanup(project.id);

        const traceId = uuid7();
        const rootSpanId = uuid7();
        const childSpanId = uuid7();
        const rootSpanName = `${testNamespace}-batch-root-span`;
        const childSpanName = `${testNamespace}-batch-child-span`;
        const tag = `${testNamespace}-batch-patched`;

        /**
         * Per-entity, per-field markers.
         *
         * Distinct per entity as well as per field, because the Logs table
         * assertion below is "each row carries its OWN markers": a bulk write
         * that wrote one row's payload into every row answers 204 and lists
         * three plausible rows, and a marker shared across entities would pass
         * it.
         */
        const markers = {
          trace: {
            input: `${testNamespace}-trace-input-marker`,
            output: `${testNamespace}-trace-output-marker`,
            metadata: `${testNamespace}-trace-metadata-marker`,
          },
          root: {
            input: `${testNamespace}-root-input-marker`,
            output: `${testNamespace}-root-output-marker`,
            metadata: `${testNamespace}-root-metadata-marker`,
          },
          child: {
            input: `${testNamespace}-child-input-marker`,
            output: `${testNamespace}-child-output-marker`,
            metadata: `${testNamespace}-child-metadata-marker`,
          },
        } as const;

        const payload = (entity: 'trace' | 'root' | 'child') => ({
          input: field(markers[entity].input),
          output: field(markers[entity].output),
          metadata: field(markers[entity].metadata),
        });

        /**
         * Assert one entity's three fields came back whole and in their own
         * fields.
         *
         * `read` is the object the by-id endpoint answered. Each field is
         * asserted NOT null before anything is compared: a blanked payload is
         * precisely the regression, and a `?? ''` or an optional chain would turn
         * it into a silent pass.
         */
        const expectFieldsIntact = (
          read: Record<PayloadField, unknown>,
          entity: 'trace' | 'root' | 'child',
          what: string,
        ): void => {
          for (const key of PAYLOAD_FIELDS) {
            const value = read[key] as { marker?: unknown; filler?: unknown } | null;
            expect(value, `${what}'s ${key} came back at all`).not.toBeNull();
            expect(value!.marker, `${what}'s ${key} is the field it was written as`).toBe(
              markers[entity][key],
            );
            expect(typeof value!.filler, `${what}'s ${key} filler is still a string`).toBe(
              'string',
            );
            const filler = value!.filler as string;
            expect(filler.length, `${what}'s ${key} is its full written length`).toBe(
              FILLER.length,
            );
            expect(sha256(filler), `${what}'s ${key} is byte-identical to what was written`).toBe(
              sha256(FILLER),
            );
          }
        };

        await test.step('POST /traces/batch with ~1 MiB in each of the three fields', async () => {
          await backendClient.createTracesBatch({
            projectName: project.name,
            traces: [{ id: traceId, name: `${testNamespace}-batch-host-trace`, ...payload('trace') }],
          });
        });

        await test.step('POST /spans/batch with a root span and a child, each carrying the same three fields', async () => {
          // One request with both spans, not two: the streamed bulk body is what
          // 9801 rewrote, and a batch of one would not exercise the row
          // boundaries inside it — which is where a truncation lands.
          await backendClient.createSpansBatch({
            projectName: project.name,
            spans: [
              { id: rootSpanId, traceId, name: rootSpanName, ...payload('root') },
              {
                id: childSpanId,
                traceId,
                parentSpanId: rootSpanId,
                name: childSpanName,
                ...payload('child'),
              },
            ],
          });
        });

        await test.step('The batch-written trace reads back byte-identically', async () => {
          await expect
            .poll(async () => (await backendClient.getTracePayload(traceId))?.id ?? null, {
              message: `the batch-written trace ${traceId} is readable by id`,
              timeout: 180_000,
              intervals: [1_000, 2_000, 5_000],
            })
            .toBe(traceId);

          const read = await backendClient.getTracePayload(traceId);
          expect(read, 'the trace is readable by id').not.toBeNull();
          expectFieldsIntact(
            { input: read!.input, output: read!.output, metadata: read!.metadata },
            'trace',
            'the batch-written trace',
          );
        });

        await test.step('Both batch-written spans read back byte-identically', async () => {
          for (const [entity, spanId, spanName] of [
            ['root', rootSpanId, rootSpanName],
            ['child', childSpanId, childSpanName],
          ] as const) {
            await expect
              .poll(async () => (await backendClient.getSpanPayload(spanId))?.name ?? null, {
                message: `the batch-written span ${spanName} is readable by id`,
                timeout: 180_000,
                intervals: [1_000, 2_000, 5_000],
              })
              .toBe(spanName);

            const read = await backendClient.getSpanPayload(spanId);
            expect(read, `the ${entity} span is readable by id`).not.toBeNull();
            expectFieldsIntact(
              { input: read!.input, output: read!.output, metadata: read!.metadata },
              entity,
              `the batch-written ${entity} span`,
            );
          }
        });

        await test.step('A tag-only PATCH on the batch-written root span leaves all three payloads byte-identical', async () => {
          // The two write paths meeting: the row was created by the streamed
          // bulk insert and is now updated by the single-row path, which
          // resolves the existing row and merges. A tags-only body is the
          // sharpest probe available — every payload field is absent from the
          // request, so every payload field is what a missed lookup destroys.
          const result = await backendClient.updateSpan({
            spanId: rootSpanId,
            projectName: project.name,
            traceId,
            tags: [tag],
          });
          expect(result.status, 'the tag-only update landed').toBe(204);

          await expect
            .poll(async () => (await backendClient.getSpanPayload(rootSpanId))?.tags ?? null, {
              message: `the ${tag} tag is visible on a by-id read`,
              timeout: 180_000,
              intervals: [1_000, 2_000, 5_000],
            })
            .toEqual([tag]);

          const read = await backendClient.getSpanPayload(rootSpanId);
          expect(read, 'the root span is still readable after the update').not.toBeNull();
          expectFieldsIntact(
            { input: read!.input, output: read!.output, metadata: read!.metadata },
            'root',
            'the updated root span',
          );
        });

        await test.step('The truncated list read returns slim copies — shorter, not blank, and each in its own field', async () => {
          // Waited for first: the list read is a different index from the by-id
          // reads above, so a span can be readable by id and not yet listed. The
          // hard assertions below then run on a settled read.
          await expect
            .poll(
              async () => {
                const page = await backendClient.listLogsPage({
                  entity: 'spans',
                  projectId: project.id,
                  truncate: true,
                });
                return [rootSpanId, childSpanId].every((id) =>
                  page.rows.some((row) => row.id === id),
                );
              },
              {
                message: 'both batch-written spans appear in the truncated list read',
                // Generous because `listLogsPage` may stand off for ~2 minutes of
                // its own on a rate limit before it even answers once.
                timeout: 300_000,
                intervals: [1_000, 2_000, 5_000],
              },
            )
            .toBe(true);

          const truncated = await backendClient.listLogsPage({
            entity: 'spans',
            projectId: project.id,
            truncate: true,
          });

          for (const [entity, spanId] of [
            ['root', rootSpanId],
            ['child', childSpanId],
          ] as const) {
            const row = truncated.rows.find((r) => r.id === spanId);
            expect(row, `the ${entity} span is in the truncated list read`).toBeDefined();

            // Only input and output: `truncate=true` returns `metadata` in full
            // (`SpanDAO` has `input_slim` and `output_slim` columns and no
            // metadata equivalent). The 2.4.12 exploration measured a 1 MiB
            // metadata field coming back at 1,048,649 bytes on a list read and
            // filed it as by design and pre-dating 9801, so pinning either
            // behaviour here would be guessing which is right — the same
            // reasoning `span-large-payload-round-trip.spec.ts` records.
            for (const key of ['input', 'output'] as const) {
              const slim = JSON.stringify(row![key] ?? null);
              expect(slim, `the ${entity} span's truncated ${key} is not blank`).not.toBe('null');
              expect(
                slim.length,
                `the ${entity} span's truncated ${key} carries something`,
              ).toBeGreaterThan(0);
              expect(
                slim.length,
                `the ${entity} span's truncated ${key} is a slim copy, not the whole megabyte`,
              ).toBeLessThan(SLIM_CEILING_BYTES);
              expect(
                slim,
                `the ${entity} span's truncated ${key} is a copy of ${key}, not of another field`,
              ).toContain(markers[entity][key]);
            }
          }
        });

        await test.step('The Logs (Spans) table shows each row carrying its own markers', async () => {
          const logs = new LogsPage(page);
          await logs.gotoSpans(project.id);
          // Settled on the population the footer reports, which is the estate's
          // readiness signal for the Spans view (`spans-view-pagination.spec.ts`,
          // `logs-column-sorting.spec.ts`): `waitForReady()` waits on the TRACES
          // tab's "Traces <n>" metrics text and its "No traces yet" empty state,
          // neither of which this tab renders. The number is also an assertion —
          // this is a per-test project, so a batch that wrote one span instead of
          // two fails here rather than in the per-row lookups below.
          await expect
            .poll(() => logs.readPaginationTotal(), {
              message: 'both batch-written spans are listed on the Spans tab',
              timeout: 120_000,
              intervals: [1_000, 2_000, 5_000],
            })
            .toBe(2);

          for (const [entity, spanId] of [
            ['root', rootSpanId],
            ['child', childSpanId],
          ] as const) {
            await expect(
              logs.spanRow(spanId),
              `exactly one row for the ${entity} span`,
            ).toHaveCount(1, { timeout: 60_000 });

            for (const key of ['input', 'output'] as const) {
              const cell = logs.payloadPreviewCell(spanId, key);
              await expect(
                cell,
                `exactly one ${key} cell for the ${entity} span`,
              ).toHaveCount(1);
              // Containment, not an exact text: no prettifier claims a
              // `{marker, filler}` payload, so the cell legitimately renders the
              // slim copy as JSON — and `PrettyCell` cuts that at 10,000
              // characters. What is being asserted is that the cell is not blank
              // and that the bytes in it are this row's own field, which is what
              // a bulk write that crossed its rows over gets wrong.
              await expect(
                cell,
                `the ${entity} span's ${key} cell carries its own ${key} marker`,
              ).toContainText(markers[entity][key], { timeout: 60_000 });
              for (const other of PAYLOAD_FIELDS.filter((f) => f !== key)) {
                await expect(
                  cell,
                  `the ${entity} span's ${key} cell does not carry its ${other} marker`,
                ).not.toContainText(markers[entity][other]);
              }
            }
          }
        });

        await test.step('The child span’s panel renders each section with its own marker', async () => {
          const logs = new LogsPage(page);
          // `gotoTraces`, not `goto`: the step above left the Spans tab active
          // and the page remembers the choice per project in localStorage, so a
          // bare `/logs` would come back on Spans and `waitForReady` — which
          // gates on the Traces tab's own header — would never settle.
          await logs.gotoTraces(project.id);
          await logs.waitForReady({ timeout: 90_000 });

          const panel = await logs.openTraceById(traceId);
          await panel.waitForFullyLoaded();
          // Waited for explicitly and generously before selecting: this trace
          // carries ~9 MiB across three entities' payload fields, and the panel
          // fetches and renders that on open. Through `waitForSpanTreeNodes`
          // because on staging the panel's spans read can be answered 429, which
          // the panel never re-issues by itself.
          await panel.waitForSpanTreeNodes([rootSpanName, childSpanName], { timeout: 90_000 });
          await panel.selectSpan(childSpanName);

          // Per SECTION, not anywhere in the panel: a payload that landed in the
          // wrong field renders its marker in the panel either way.
          for (const [section, key] of [
            ['Input', 'input'],
            ['Output', 'output'],
            ['Metadata', 'metadata'],
          ] as const) {
            await expect(
              panel.sectionText(section, markers.child[key]),
              `the ${section} section renders the child span's own marker`,
            ).toBeVisible({ timeout: 90_000 });
          }
        });
      },
    );
  },
);
