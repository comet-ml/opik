import { test, expect, CONCURRENT_BATCHES, TRACES_PER_BATCH } from '@e2e/fixtures';
import { ConfigurationPage } from '@e2e/pom/configuration.page';

/**
 * Concurrent trace batches naming brand-new environments are all accepted, no
 * trace is lost, and the registry converges on every name — opik#10054,
 * OPIK-9508.
 *
 * ## What the PR fixed, and what that makes worth asserting
 *
 * Auto-create used to run its lookup and insert on the `boundedElastic` pool
 * from inside the ingest chain. A burst of batches each naming a new
 * environment could exhaust that pool and deadlock it, which a client
 * experiences as ingestion HANGING — every write, not just the environment
 * registration. 10054 made the path reactive and put the create behind a
 * best-effort lock with its own concurrency cap.
 *
 * All four `configuration.environment-*` capabilities read `covered: false`, and
 * this is the ingestion path every user's data takes.
 *
 * ## The properties asserted here are the deterministic ones
 *
 *  - **Every concurrent batch is answered 204, promptly.** This is the
 *    regression guard for the deadlock: a hung write is the symptom, and it is
 *    visible as a status and an elapsed time, nothing else. Sent through
 *    `createTracesBatchRaw`, which does ONE request and reports what came back
 *    — the ordinary seed helper retries 5xx, and a retry is exactly what would
 *    hide a first attempt that hung.
 *  - **No trace is lost, whatever the registry did.** Auto-create is a listener
 *    beside the write, not part of it, so the data must be complete and
 *    filterable by its `environment` value even for a name the registry has not
 *    learnt. Asserted as the whole answer per environment — the id SET, not
 *    membership — and as the whole project.
 *  - **The registry converges.** One more batch carrying a missing name creates
 *    it; that is the documented recovery and it is what makes the skip
 *    acceptable rather than data loss.
 *  - **The Environments tab lists every name.** The registry is only useful
 *    through the UI that reads it, and that is `configuration.environment-list`.
 *
 * ## Deliberately NOT asserted
 *
 * **How many names survive the first burst.** `environment.autoCreateConcurrency`
 * is per-pod and the lock is per-workspace, so the number depends on pod count
 * and timing — the exploration saw 12 of 16 on staging. Pinning it would be
 * flake dressed as coverage. **Nor that ONE resend is always enough**: a resend
 * races the same lock as everything else in the workspace. What is pinned is
 * that sequential resends converge within a bounded number of rounds, which is
 * the property a user relies on.
 *
 * ## One test, not two
 *
 * The API and UI halves share one seeding of {@link CONCURRENT_BATCHES}
 * environments, and the registry has a hard per-workspace cap
 * (`environment.maxPerWorkspace`, 100). Two tests would hold 32 of them at once
 * in a shared workspace alongside every other environment spec, which is a
 * flake source worse than the lost ability to fail the halves separately. The
 * steps are coarse enough that the trace says which half broke.
 */

/**
 * The elapsed-time ceiling for one concurrent batch, in ms.
 *
 * Not a performance budget — it is the line between "answered" and "hung", and
 * it is deliberately far above what a healthy request takes (the exploration
 * measured 0.20–0.45s on staging). A deadlocked pool does not answer in 45
 * seconds; a loaded one does. Anything tighter would be measuring staging's
 * weather.
 */
const BATCH_ANSWER_CEILING_MS = 45_000;

/** How many sequential rounds of resends the registry may take to converge. */
const MAX_RESEND_ROUNDS = 4;

/**
 * How long the 32 seeded traces may take to become readable after the burst.
 *
 * The batch endpoint answers 204 on enqueue, so this is ingest latency and
 * nothing to do with opik#10054's fix. Generous because the burst deliberately
 * sends everything at once.
 */
const TRACES_READABLE_TIMEOUT_MS = 120_000;

/** How long one name may take to appear in the registry after a resend. */
const REGISTERED_TIMEOUT_MS = 60_000;

/**
 * How long the registry is given to settle after the burst, before the first
 * resend round. Long enough that a name which merely needed time is not counted
 * as skipped — the resend would be harmless either way, but the round count is
 * reported and a reader should be able to trust it.
 */
const SETTLE_AFTER_BURST_MS = 20_000;

/** How long between two reads of the registry while waiting for it to converge. */
const REGISTRY_POLL_INTERVAL_MS = 2_000;

test.describe(
  'Configuration — the environment registry under concurrent ingestion',
  { tag: ['@t2-cuj', '@area:configuration'] },
  () => {
    test(
      'concurrent batches naming new environments are all accepted, every trace lands, and the registry converges on all of them',
      {
        tag: [
          '@cap:configuration.environment-auto-register',
          '@cap:configuration.environment-list',
        ],
      },
      async ({ autoCreatedEnvironments, backendClient, page }) => {
        // The budget is dominated by waiting on an asynchronous registry: a
        // settle window plus up to MAX_RESEND_ROUNDS × REGISTERED_TIMEOUT_MS,
        // before the browser is opened at all. The 90s default would expire
        // mid-convergence and report a timeout where the finding is "the
        // registry never caught up".
        test.setTimeout(600_000);

        const seed = autoCreatedEnvironments;
        const configuration = new ConfigurationPage(page);

        await test.step(`Fire ${CONCURRENT_BATCHES} batches at once, each naming a new environment`, async () => {
          // All in flight together: the subject is what happens when more
          // batches want the create path than `autoCreateConcurrency` allows,
          // and a sequential send would never reach it.
          const answers = await Promise.all(
            seed.batches.map((batch) =>
              backendClient
                .createTracesBatchRaw({
                  projectName: seed.projectName,
                  traces: batch.traces,
                })
                .then((answer) => ({ ...answer, environment: batch.environment })),
            ),
          );

          // Asserted over the whole set rather than per promise so a reader of
          // the failure sees which batches were refused and which hung, not
          // just the first one.
          expect(
            answers
              .filter((a) => a.status !== 204)
              .map((a) => `${a.environment}: ${a.status} ${a.message}`),
            'every concurrent batch is accepted — a name the registry cannot take yet must not ' +
              'make the trace write fail',
          ).toEqual([]);
          expect(
            answers
              .filter((a) => a.elapsedMs > BATCH_ANSWER_CEILING_MS)
              .map((a) => `${a.environment}: ${a.elapsedMs}ms`),
            `every batch answered inside ${BATCH_ANSWER_CEILING_MS}ms — the deadlock opik#10054 ` +
              'fixed showed up as writes that never returned',
          ).toEqual([]);
        });

        await test.step('Every seeded trace is readable and carries its own environment', async () => {
          // Before the registry is examined at all: the data is the part a user
          // cannot afford to lose, and it is complete whether or not the name
          // was registered.
          //
          // Polled, not read once. `POST /v1/private/traces/batch` answers 204
          // as soon as the write is enqueued — that is the whole reason the
          // burst above can be timed — so the rows become readable a moment
          // later, and `createTracesBatchRaw` deliberately does not wait for
          // them the way the seed helper's callers do. Compared as the whole
          // project read rather than a count, so a burst that landed only part
          // of a batch times out here saying exactly which ids never arrived.
          await expect
            .poll(
              async () =>
                (
                  await backendClient.listTraceIds({
                    projectId: seed.projectId,
                    size: seed.allTraceIds.length + 10,
                  })
                ).sort(),
              {
                message:
                  'the project must hold exactly the seeded traces — auto-create is a listener ' +
                  'beside the write, so the data is complete whatever the registry did with ' +
                  'the names, and no batch may be half-written',
                timeout: TRACES_READABLE_TIMEOUT_MS,
                intervals: [2_000, 2_000, 5_000],
              },
            )
            .toEqual(seed.allTraceIds);

          // Every row is in by now, so each filtered read is the WHOLE answer
          // for that environment and a filter that leaked another batch's rows
          // fails here rather than merely looking short.
          for (const batch of seed.batches) {
            const matching = await backendClient.listTraceIds({
              projectId: seed.projectId,
              filters: [
                { field: 'environment', operator: '=', value: batch.environment, type: 'string' },
              ],
            });
            expect(
              [...matching].sort(),
              `exactly the ${TRACES_PER_BATCH} traces of batch '${batch.environment}' carry it`,
            ).toEqual(seed.traceIdsIn(batch.environment));
          }
        });

        await test.step('Sequential resends complete the registry', async () => {
          /**
           * The planned names the registry does not hold, re-read until there
           * are none or `timeoutMs` passes.
           *
           * Returns rather than asserts, so the caller can resend and come
           * back. The delay between reads is a POLL INTERVAL, not a wait on
           * elapsed time: the loop only ever leaves because it observed the
           * registry's state or ran out of budget, never because time passed
           * and it assumed something had happened.
           */
          const missingAfter = async (timeoutMs: number): Promise<string[]> => {
            const deadline = Date.now() + timeoutMs;
            for (;;) {
              const have = new Set((await backendClient.listEnvironments()).map((e) => e.name));
              const missing = seed.names.filter((name) => !have.has(name));
              if (missing.length === 0 || Date.now() >= deadline) return missing;
              await new Promise((resolve) => setTimeout(resolve, REGISTRY_POLL_INTERVAL_MS));
            }
          };

          // The burst's own registrations are given time to land first, so a
          // name that was merely slow is not resent as if it had been skipped.
          let missing = await missingAfter(SETTLE_AFTER_BURST_MS);
          let rounds = 0;

          while (missing.length > 0 && rounds < MAX_RESEND_ROUNDS) {
            rounds++;
            for (const name of missing) {
              const batch = seed.batches.find((b) => b.environment === name);
              if (batch === undefined) throw new Error(`no planned batch for '${name}'`);
              // The same trace ids, so this is an upsert and not a second set
              // of rows — `allTraceIds` stays the whole truth for the read
              // above and for teardown.
              const answer = await backendClient.createTracesBatchRaw({
                projectName: seed.projectName,
                traces: batch.traces,
              });
              expect(
                answer.status,
                `the resend carrying '${name}' is accepted too: ${answer.message}`,
              ).toBe(204);
            }
            missing = await missingAfter(REGISTERED_TIMEOUT_MS);
          }

          expect(
            missing,
            `every name reached the workspace registry within ${MAX_RESEND_ROUNDS} sequential ` +
              'resend rounds — one more batch carrying a skipped name is the documented recovery',
          ).toEqual([]);

          // Not an assertion: how many rounds it took is the one number here
          // that legitimately varies with pod count and load, and a reader of a
          // future failure wants to know it was not zero.
          test
            .info()
            .annotations.push({ type: 'resend-rounds', description: String(rounds) });
        });

        await test.step('The Environments tab lists exactly the names this seed registered', async () => {
          // The ids come from the registry, so the UI assertion is against the
          // same identity the delete endpoint and the table's `data-row-id` use.
          const wanted = new Set(seed.names);
          const mine = (await backendClient.listEnvironments()).filter((e) => wanted.has(e.name));
          expect(
            mine.map((e) => e.name).sort(),
            'the registry read the UI will render holds all of them',
          ).toEqual([...seed.names].sort());

          await configuration.gotoEnvironments();
          // Searched rather than scanned: the tab lists a SHARED workspace's
          // whole registry, so "my 16 are among them" would pass over a page
          // that also rendered rows it should not have. The fixture asserted no
          // pre-existing name shares this prefix, which is what makes the
          // searched answer an exact set.
          await configuration.searchEnvironments(seed.namePrefix);
          await expect(
            configuration.environmentRows,
            `the searched table holds exactly the ${CONCURRENT_BATCHES} seeded environments`,
          ).toHaveCount(CONCURRENT_BATCHES);
          expect(
            await configuration.readEnvironmentIdsOnPage(),
            'and they are the very rows the registry answered, by id',
          ).toEqual(mine.map((e) => e.id).sort());

          for (const environment of mine) {
            await expect(
              configuration.environmentNameCell(environment.id),
              `'${environment.name}' is rendered in its own row's Name cell`,
            ).toContainText(environment.name);
          }
        });
      },
    );
  },
);
