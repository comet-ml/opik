import {
  test,
  expect,
  MISSING_TRACE_NODE_NAME,
  ORPHANS_CHIP_ID,
} from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';

/**
 * The trace panel opened on a span whose trace was never received
 * (opik#9865 · OPIK-8513).
 *
 * The silent half of the change. `TraceTreeViewer` used to require a trace to
 * build anything, so a span whose trace was missing opened a panel with an
 * empty shell — and `TraceDetailsActionsPanel` went on offering "Delete trace"
 * for a trace that does not exist. Both look exactly as healthy as a correct
 * panel to anything that only checked the sheet opened.
 *
 * Every "the control is absent" assertion here is paired with the SAME control
 * asserted PRESENT on an ordinary trace in the same project — the second test
 * below. Without that pairing the whole spec is satisfied by a panel that
 * renders nothing at all for anybody, which is the pre-change behaviour.
 *
 * The depth map discriminates three distinct failures at once: a span missing
 * from the tree (the regression), a tree flattened to its root, and a real child
 * wrongly re-parented. See `TracePanelPage.spanTreeDepths` for why depth is read
 * from padding rather than from position.
 *
 * NOT asserted here: that the OpikAssist ("Improve with Ollie") button is
 * suppressed on a missing trace. It is behind the `opik_aienabled` toggle, which
 * this deployment reports as off — so the button renders for nobody and the
 * paired present-on-an-ordinary-trace control that would make its absence mean
 * something cannot be stated. Asserting the absence alone would read as coverage
 * forever while verifying nothing.
 */
test.describe(
  'Trace panel — a span whose trace is missing',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    /** Six spans, two traces, two projects, an ingestion poll and two panels. */
    test.setTimeout(300_000);

    test(
      'roots the spans under a Missing trace placeholder and withholds the trace-level actions',
      { tag: ['@cap:traces.missing-trace-panel'] },
      async ({ missingTraceSpans, project, page }) => {
        const seed = missingTraceSpans;
        const logs = new LogsPage(page);

        const panel = await test.step('Filter the Spans table to the orphans and open one', async () => {
          await logs.gotoSpans(project.id, { timeRange: seed.timeRangePreset, size: 25 });
          expect(await logs.activeLogsTab(), 'the tab the view opened on').toBe('spans');
          await logs.toggleBooleanFilter(ORPHANS_CHIP_ID);
          await logs.waitForUrlFilters('spans', (f) => f.length === 1);
          // Through the filtered table rather than by URL: the trace the panel
          // opens on comes from the ROW's own `trace_id`, so this is the page's
          // answer about which trace that span belongs to and not one the spec
          // supplied.
          await expect(
            logs.spanRow(seed.idOf.tracedRoot),
            'the table narrowed to the orphans before the row was clicked',
          ).toHaveCount(0);
          const panel = await logs.openSpanByRow(seed.idOf.orphanRoot);
          await panel.waitForFullyLoaded();
          return panel;
        });

        await test.step('The URL names the missing trace and the clicked span', async () => {
          const params = new URL(page.url()).searchParams;
          expect(params.get('trace'), 'the trace the row click resolved').toBe(
            seed.missingTraceId,
          );
          expect(params.get('span'), 'and the span that was clicked').toBe(seed.idOf.orphanRoot);
        });

        await test.step('The panel titles itself for the trace it never received', async () => {
          await expect(
            panel.traceNameInHeader(MISSING_TRACE_NODE_NAME),
            'the header reads "Missing trace" instead of "Trace" or a name',
          ).toBeVisible();
        });

        await test.step('All three spans hang off the placeholder, with the real child still nested', async () => {
          await expect(
            panel.spansCountLabel(3),
            'the tree toolbar counts the three spans logged under the missing trace',
          ).toBeVisible();

          const depths = await panel.spanTreeDepths();
          // Asserted whole. The placeholder at 0 is the headline, but a map
          // comparison is what makes the other failure modes visible in the
          // same assertion: a missing key is the span that vanished (the
          // regression), an extra key is a span rendered twice or a span from
          // another trace leaking in, and `orphanChild` at 1 would be a tree
          // flattened to the root — which passes any check that only looked at
          // the two root-level spans.
          expect(
            depths,
            'the placeholder stands in as the root, with the parentless span and the ' +
              'one whose parent was never written beside each other under it',
          ).toEqual({
            [MISSING_TRACE_NODE_NAME]: 0,
            [seed.nameOf.orphanRoot]: 1,
            [seed.nameOf.orphanDangling]: 1,
            [seed.nameOf.orphanChild]: 2,
          });

          for (const span of seed.spans.filter((s) => s.role.startsWith('orphan'))) {
            // Stated as visibility as well as as depth: `spanTreeDepths` reads
            // mounted nodes, and a node mounted but clipped to zero height
            // would satisfy the map while showing the user nothing.
            await expect(
              panel.spanTreeNode(span.name),
              `'${span.name}' renders in the tree`,
            ).toBeVisible();
          }
        });

        await test.step("The clicked span's own payload still renders", async () => {
          // The panel having no trace must not cost the span its details: this
          // is the half of the change that keeps a traceless span inspectable
          // at all.
          await expect(
            panel.inputValue(`${seed.nameOf.orphanRoot} in`),
            "the span's input",
          ).toBeVisible();
          await expect(
            panel.outputValue(`${seed.nameOf.orphanRoot} out`),
            "and the span's output",
          ).toBeVisible();
        });

        await test.step('Selecting the placeholder explains itself and offers no actions', async () => {
          await panel.selectTraceRoot(MISSING_TRACE_NODE_NAME);
          await expect(
            panel.missingTraceExplanation,
            'the detail pane says why it is empty rather than showing a skeleton or "No Data"',
          ).toBeVisible();
          // The menu is not merely empty — it is not rendered, because there is
          // nothing trace-level left to put in it. Paired with the ordinary
          // trace below, where the same trigger must be there.
          await expect(
            panel.actionsMenuTrigger,
            'no actions-menu trigger while the placeholder is selected',
          ).toHaveCount(0);
        });

        await test.step('The arrow keys walk from the placeholder into its spans and back', async () => {
          expect(
            await panel.pressTreeArrow('down'),
            'ArrowDown moves to the first span under the placeholder',
          ).toBe(seed.idOf.orphanRoot);
          expect(
            await panel.pressTreeArrow('up'),
            'and ArrowUp returns to the placeholder, which the panel spells as an empty span',
          ).toBe('');
        });

        await test.step('With a span selected the menu exports it, and cannot delete the trace', async () => {
          await panel.selectSpan(seed.nameOf.orphanRoot);
          await panel.openActionsMenu();

          await expect(panel.actionsMenuItem('Export as CSV'), 'Export as CSV').toBeVisible();
          await expect(panel.actionsMenuItem('Export as JSON'), 'Export as JSON').toBeVisible();
          // THE assertion of this step. A delete pointed at a trace that does
          // not exist is the one action the panel must not offer, and it is also
          // the one a user would reach for on a row that looks broken.
          await expect(
            panel.actionsMenuItem('Delete trace'),
            'no "Delete trace" for a trace that was never received',
          ).toHaveCount(0);
        });
      },
    );

    test(
      'an ordinary trace in the same project keeps its name, its delete and its arrows',
      { tag: ['@cap:traces.missing-trace-panel'] },
      async ({ missingTraceSpans, project, page }) => {
        const seed = missingTraceSpans;
        const logs = new LogsPage(page);

        // The control for every absence above. A build that rendered an empty
        // panel for every trace — the behaviour before this change — passes the
        // first test's negative assertions and fails here.
        const panel = await test.step('Open the trace that WAS written', async () => {
          await logs.gotoSpans(project.id, { timeRange: seed.timeRangePreset, size: 25 });
          const panel = await logs.openTraceById(seed.tracedTraceId);
          await panel.waitForFullyLoaded();
          return panel;
        });

        await test.step('It is titled by its own name, and carries no placeholder node', async () => {
          await expect(
            panel.traceNameInHeader(seed.tracedTraceName),
            'the header reads the trace name',
          ).toBeVisible();
          await expect(
            panel.spanTreeNode(MISSING_TRACE_NODE_NAME),
            'and the tree has no "Missing trace" node in it',
          ).toHaveCount(0);
        });

        await test.step('Its own tree is the ordinary shape', async () => {
          await expect(panel.spansCountLabel(2), 'the toolbar counts its two spans').toBeVisible();
          expect(
            await panel.spanTreeDepths(),
            'the trace at the root, its span under it, and that span’s child one deeper',
          ).toEqual({
            [seed.tracedTraceName]: 0,
            [seed.nameOf.tracedRoot]: 1,
            [seed.nameOf.tracedChild]: 2,
          });
        });

        await test.step('The arrow keys walk its tree the same way', async () => {
          // Select the root first, which the sibling test gets for free: it
          // reaches its panel by CLICKING a row, so the document already has
          // focus inside the panel, while this control reaches it by URL and a
          // fresh navigation leaves focus on `<body>`. The arrow hotkey is
          // registered by `ResizableSidePanel`, so a press with focus outside it
          // changes nothing and the wait for a new `span` param times out.
          // Clicking the root is also what a user does before walking the tree,
          // and it starts the walk from the same place the sibling does.
          await panel.selectTraceRoot(seed.tracedTraceName);
          expect(
            await panel.pressTreeArrow('down'),
            'ArrowDown moves from the trace to its first span',
          ).toBe(seed.idOf.tracedRoot);
          expect(
            await panel.pressTreeArrow('up'),
            'and ArrowUp returns to the trace',
          ).toBe('');
        });

        await test.step('And the actions menu still offers to delete the trace', async () => {
          await panel.openActionsMenu();
          await expect(panel.actionsMenuItem('Export as CSV'), 'Export as CSV').toBeVisible();
          await expect(panel.actionsMenuItem('Export as JSON'), 'Export as JSON').toBeVisible();
          await expect(
            panel.actionsMenuItem('Delete trace'),
            '"Delete trace" is offered for a trace that exists — the control that makes its ' +
              'absence on a missing trace a fact about this build rather than about the install',
          ).toBeVisible();
        });
      },
    );
  },
);
