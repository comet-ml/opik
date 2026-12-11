import type { Page, Locator } from '@playwright/test';
import { expect, test } from '@playwright/test';

/**
 * The controls the workspace Dashboards list and a project's Dashboards list
 * genuinely SHARE.
 *
 * Both pages are thin wrappers over one component (`DashboardsTable.tsx`, new
 * in opik#10257 — `DashboardsPage.tsx` went from 454 lines to 6), so the row
 * checkboxes, the bulk-delete control and its confirmation are the same DOM on
 * both. They live here rather than being written twice in `DashboardsPage` and
 * `ProjectDashboardsPage` because a selector copied into two page objects is a
 * selector that gets fixed in one of them.
 *
 * This is the same shape `add-widget-control.ts` already uses for the widget
 * panel both dashboards share.
 */

/**
 * The bulk-delete control in the list's toolbar.
 *
 * An icon-only `Button` whose only label is a `TooltipWrapper`, and
 * `TooltipWrapper` contributes no accessible name — it renders the text into a
 * portalled tooltip, not into `aria-label`. So there is no role- or
 * label-based selector for it, and this page object drives a DEPLOYED release
 * build, where a `data-testid` added alongside the spec would not exist in the
 * app under test. The Lucide icon class is what is left, and it is the same
 * last resort `playground.page.ts` takes for its own trash control.
 *
 * `svg.lucide-trash` resolves to exactly one button on both lists (verified
 * against staging at 2.4.17); the icon also carries `lucide-trash-2`, so either
 * class would do. A `data-testid` on `DashboardsActionsPanel` is the right fix
 * and should land with the next change to that component.
 */
export const bulkDeleteButton = (page: Page): Locator =>
  page.locator('button:has(svg.lucide-trash)');

/** A row's selection checkbox, which is what feeds the bulk-delete panel. */
export const rowCheckbox = (row: Locator): Locator =>
  row.getByRole('checkbox', { name: 'Select row', exact: true });

/**
 * Ticks the selection checkbox of each named row and leaves them selected.
 *
 * Each row is asserted to resolve to exactly one element before it is ticked,
 * and to report itself checked afterwards. Both halves matter: the list
 * re-sorts as pins land and re-renders as the selection query param is written,
 * so a click dispatched across a re-render toggles nothing while still counting
 * as a successful click — and the only symptom would be a bulk delete that
 * removed fewer rows than the test believes it selected, which is
 * indistinguishable from the regression the test exists to catch.
 */
export const selectRows = async (
  page: Page,
  row: (name: string) => Locator,
  names: string[],
): Promise<void> => {
  await test.step(`Select ${names.length} row(s) in the dashboards table`, async () => {
    for (const name of names) {
      const target = row(name);
      await expect(target, `exactly one row for "${name}"`).toHaveCount(1);
      const checkbox = rowCheckbox(target);
      await expect(async () => {
        await checkbox.click({ timeout: 2_000 });
        await expect(checkbox).toHaveAttribute('aria-checked', 'true');
      }, `the row for "${name}" registered as selected`).toPass();
    }
    await expect(
      bulkDeleteButton(page),
      'the toolbar bulk-delete control is enabled once rows are selected',
    ).toBeEnabled();
  });
};

/**
 * Bulk-deletes the current selection through the toolbar control and its
 * confirmation dialog.
 *
 * The dialog is matched on its own heading — "Delete dashboards", plural, which
 * is `DashboardsActionsPanel`'s and NOT the row menu's singular "Delete
 * dashboard" — so a test that reached the wrong control fails here rather than
 * deleting one row and asserting about three.
 */
export const bulkDeleteSelected = async (page: Page): Promise<void> => {
  await test.step('Bulk-delete the selected dashboards', async () => {
    await bulkDeleteButton(page).click();
    const confirm = page
      .getByRole('dialog')
      .filter({ has: page.getByRole('heading', { name: 'Delete dashboards', exact: true }) });
    await confirm.waitFor({ state: 'visible' });
    await confirm.getByRole('button', { name: 'Delete dashboards', exact: true }).click();
    await confirm.waitFor({ state: 'hidden' });
  });
};

/**
 * Expands the left sidebar when it is collapsed.
 *
 * A narrow viewport — and the workspace-level dashboard route in particular —
 * starts the sidebar collapsed, which strips the accessible name off every
 * pinned link (the label only exists in the DOM while expanded; collapsed, it
 * lives in a hover tooltip). A pin assertion made without this reads as "no
 * sidebar link" for a pin that is perfectly in place.
 */
export const expandSidebar = async (page: Page): Promise<void> => {
  const expand = page.getByRole('complementary').getByRole('button', { name: 'Expand sidebar' });
  if (await expand.isVisible()) {
    await expand.click();
    await expand.waitFor({ state: 'hidden' });
  }
};
