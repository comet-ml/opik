import { test, expect, TTFT_ATTR } from '@e2e/fixtures';
import type { SpanPayload } from '@e2e/core/backend';

/**
 * `gen_ai.response.time_to_first_chunk` arrives in SECONDS and is stored in
 * MILLISECONDS, and a value the conversion cannot use is skipped rather than
 * stored or fatal to the export (OPIK-9428, opik#9981).
 *
 * The estate has nothing on this at all: `grep -rni 'ttft|time_to_first'` over
 * the whole of `tests_end_to_end` returns no match. A unit error in a latency
 * number is read as real for weeks — 1.25 stored where 1250 belongs is not an
 * error anywhere, it is a span that looks a thousand times faster than it was.
 *
 * ## API only, and deliberately
 *
 * The product renders ttft nowhere outside `explainStore.ts`, so there is no
 * page on which a wrong value would be visible and no UI assertion that could
 * discriminate. Driving a browser would add a rendering failure mode to a claim
 * about arithmetic. The field is read back through
 * `GET /v1/private/spans/{id}`, which is the only handle there is on it.
 *
 * ## The seven invalid vectors carry as much weight as the three valid ones
 *
 * The difference between "a bad attribute is ignored" and "a bad attribute
 * drops a customer's batch" is the whole operational risk here, and only the
 * second is a defect worth paging someone about. So each of the seven is
 * asserted three ways: the export answered 200, the span is stored, and it
 * carries no ttft.
 *
 * And "carries no ttft" is only evidence of a rejection because an eleventh
 * span sends the attribute not at all. Without that control, a build that had
 * stopped reading the attribute entirely would satisfy every skip assertion in
 * the list and fail none of them — it is the only thing that tells "this value
 * was refused" from "this field is never populated".
 *
 * Deterministic and free: attribute values only, no model call, no clock.
 */

test.describe(
  'OTel ingestion — time to first chunk, in milliseconds',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      'seconds become milliseconds, and every value the conversion refuses leaves the span stored without one',
      { tag: ['@cap:traces.otel-ttft-mapping'] },
      async ({ otelTtftSpans, project, backendClient }) => {
        const expectedCount = otelTtftSpans.vectors.length + 1;

        const byName = await test.step('Every span of the export is stored, including the ones with a bad attribute', async () => {
          // This step IS the "not fatal" half of the claim. The fixture already
          // failed the test if the export answered anything but 200; what
          // remains is that the batch was not silently thinned afterwards, and
          // a count is how that shows up — one span rejected downstream would
          // read here as ten instead of eleven.
          await expect
            .poll(async () => (await backendClient.listSpanRefs({ projectId: project.id })).length, {
              timeout: 60_000,
              intervals: [500, 1_000, 2_000],
            })
            .toBe(expectedCount);

          const spans = await backendClient.listSpanRefs({ projectId: project.id });
          expect(spans, 'the project carries exactly the seeded spans').toHaveLength(expectedCount);
          const map = new Map(spans.map((s) => [s.name, s.id]));
          expect(map.size, 'every seeded span has its own name').toBe(expectedCount);
          return map;
        });

        const controlTtft = await test.step('A span that sent no attribute at all stores no ttft — the control', async () => {
          // Read first, so every "no ttft" below is compared against a value
          // this environment actually produced for an absent attribute rather
          // than against the spec's idea of one.
          const id = byName.get(otelTtftSpans.controlName);
          expect(id, 'the fixture must seed a span that sends no ttft attribute').toBeDefined();
          const payload = await backendClient.getSpanPayload(id!);
          expect(payload, 'the control span is readable by id').not.toBeNull();
          expect(
            payload!.ttft,
            'a span that never reported a ttft must carry none — if this were a number, ' +
              'the skip assertions below would be comparing against the wrong baseline',
          ).toBeNull();
          return payload!.ttft;
        });

        // Read once per span, and re-read by nobody. Each payload answers three
        // of the assertions below, and fetching it per assertion turns a
        // ten-span seed into thirty reads against a per-workspace rate limit —
        // a burst this spec has no reason to make.
        const payloads = await test.step('Read each vector’s stored payload', async () => {
          const read = new Map<string, SpanPayload>();
          for (const vector of otelTtftSpans.vectors) {
            const payload = await backendClient.getSpanPayload(byName.get(vector.name) ?? '');
            expect(
              payload,
              `${vector.key} is stored and readable by id, whatever its attribute was`,
            ).not.toBeNull();
            read.set(vector.key, payload!);
          }
          return read;
        });

        await test.step('Each valid value is stored as its own millisecond count', async () => {
          for (const vector of otelTtftSpans.vectors.filter((v) => v.expectedMillis !== null)) {
            // An equality on the number, not a range: the failure mode is a
            // factor of exactly 1,000, and `toBeCloseTo` with a loose
            // precision is what would let it through.
            expect(payloads.get(vector.key)!.ttft, `${vector.key}: ${vector.rule}`).toBe(
              vector.expectedMillis,
            );
          }
        });

        await test.step('Each refused value leaves the span with the same absent ttft the control has', async () => {
          for (const vector of otelTtftSpans.vectors.filter((v) => v.expectedMillis === null)) {
            expect(payloads.get(vector.key)!.ttft, `${vector.key}: ${vector.rule}`).toBe(
              controlTtft,
            );
          }
        });

        await test.step('The attribute never falls through into the span’s output', async () => {
          // The rule that would be easiest to lose. There is also a
          // `gen_ai.response` PREFIX rule that buckets anything starting with
          // it into the span's OUTPUT, and the exact ttft rule is what stops
          // the attribute going there — so a build that lost the exact rule
          // would publish a raw seconds value inside the rendered answer while
          // every "no ttft" assertion above still passed.
          //
          // Asserted for all ten, not only the refused ones: the valid vectors
          // are where a rule that matched BOTH would store the value twice,
          // and that is the shape a reader of the span would notice least.
          for (const vector of otelTtftSpans.vectors) {
            expect(
              JSON.stringify(payloads.get(vector.key)!.output ?? {}),
              `${vector.key}: ${TTFT_ATTR} is consumed by the exact rule, so it must not also ` +
                `reach the output through the gen_ai.response prefix`,
            ).not.toContain('time_to_first_chunk');
          }
        });
      },
    );
  },
);
