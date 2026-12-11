import { test, expect } from '@e2e/fixtures';
import {
  ProjectDashboardsPage,
  DEFAULT_PROJECT_VIEW_NAME,
} from '@e2e/pom/project-dashboards.page';

/**
 * What an Experiments Leaderboard widget RANKS and SHOWS (opik#10257,
 * OPIK-9552).
 *
 * The widget's existing coverage stops at the request: its unit tests assert
 * the `projectId` scoping and the "Ignores time range" tag, and
 * `project-dashboard-pins.spec.ts` asserts that the leaderboard "landed on the
 * dashboard" and carries that tag. Nothing anywhere checks a row, an order or a
 * value — on a widget whose entire purpose is to produce an ordering, which is
 * the one output a reader cannot sanity-check by eye.
 *
 * ## What makes this deterministic rather than plausible
 *
 * The seed is built so that every wrong answer is a DIFFERENT answer:
 *
 * - **Creation order is mid, low, high**, which ranks as high, mid, low. So a
 *   leaderboard that ignored its ranking metric and fell back to creation order
 *   — or to its reverse — renders a sequence this test rejects. A seed created
 *   in ranked order would pass with the ranking removed entirely.
 * - **No average is one of its own experiment's item scores.** 0.5 is the mean
 *   of 0.4 and 0.6, 0.1 of 0.0 and 0.2, 0.9 of 0.8 and 1.0. A cell that
 *   reported an item's score rather than the experiment's average cannot match,
 *   and nor can one reporting a sum (1.0, 0.2, 1.8).
 * - **The rows are addressed by experiment id**, through the `data-row-id` the
 *   shared `DataTable` stamps, and the cells through `data-cell-id`. So the
 *   order assertion is about which experiment is in which position rather than
 *   about text that two experiments could share, and no assertion depends on
 *   column order — which this table lets a user change and persists.
 * - **The fixture does not hand over until the server's roll-up equals the
 *   three averages.** That is what stops the test being unfalsifiable: the
 *   editor only offers a ranking metric once the project's experiments report
 *   that score, so a widget added before the roll-up landed would rank on
 *   nothing and still render three rows.
 */
test.describe(
  'Experiments Leaderboard — ranking and values',
  { tag: ['@t2-cuj', '@area:dashboards'] },
  () => {
    test.slow();

    test(
      'the leaderboard ranks on the score average and shows each experiment its own',
      { tag: ['@cap:dashboards.add-widget'] },
      async ({ rankedLeaderboardExperiments, page }) => {
        const { project, scoreName, created, ranked } = rankedLeaderboardExperiments;
        const dash = new ProjectDashboardsPage(page, project.id);

        await test.step('Open the seeded Project overview', async () => {
          const seeded = await dash.gotoAndAwaitSeed();
          expect(
            seeded.defaults.map((entry) => entry.name),
            "the project's seeded default",
          ).toEqual([DEFAULT_PROJECT_VIEW_NAME]);
          await dash.openFromList(DEFAULT_PROJECT_VIEW_NAME, seeded.defaults[0].id);
          await dash.waitForDashboard(DEFAULT_PROJECT_VIEW_NAME);
        });

        await dash.addExperimentsLeaderboardWidget(scoreName);

        await test.step('It lists exactly the three seeded experiments', async () => {
          // The count first: an order assertion over a list that is missing a
          // row, or carrying a fourth from somewhere else, would otherwise fail
          // with a message about positions rather than about membership.
          await expect(
            dash.leaderboardWidget().locator('tr[data-row-id]'),
            'one row per seeded experiment',
          ).toHaveCount(created.length);
        });

        await test.step('They are ordered best-first by their score average', async () => {
          // Retried through `expect.poll` because the ranking is served by a
          // SECOND request: the widget lists the experiments with one query and
          // numbers them with another (`experiments-ranking`), so the rows can
          // render a beat before the order and the ranks settle.
          await expect
            .poll(() => dash.leaderboardRowIds(), {
              message:
                `ranked highest-first the order is ${ranked.map((e) => e.name).join(' > ')}, ` +
                `which is neither the creation order (${created
                  .map((e) => e.name)
                  .join(', ')}) nor its reverse`,
            })
            .toEqual(ranked.map((experiment) => experiment.id));
        });

        await test.step('Each row carries its own average and its own rank', async () => {
          for (const experiment of ranked) {
            // The score column's id is `feedback_scores_<name>` — the score
            // column id with its dot replaced — and the value is rendered by
            // `formatScoreDisplay`, which is lodash `round(value, 2)`. Every
            // seeded average is already two decimals, so the expected text is
            // the number as JS stringifies it.
            await expect(
              dash.leaderboardCell(experiment.id, `feedback_scores_${scoreName}`),
              `"${experiment.name}" shows its own average, ${experiment.average}`,
            ).toHaveText(String(experiment.average));
            await expect(
              dash.leaderboardCell(experiment.id, 'rank'),
              `"${experiment.name}" is ranked ${experiment.expectedRank}`,
            ).toHaveText(String(experiment.expectedRank));
          }
        });

        await test.step('And the widget still declares that it ignores the time range', async () => {
          // The one fact the sibling spec already asserts, kept here as the
          // positive control that this is the leaderboard widget and not some
          // other table that happened to render the same names.
          await expect(
            dash.leaderboardWidget().getByText('Ignores time range', { exact: true }),
            'the leaderboard is tagged as ignoring the dashboard date range',
          ).toBeVisible();
        });
      },
    );
  },
);
