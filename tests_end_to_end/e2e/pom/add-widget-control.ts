import { expect, test, type Locator, type Page } from '@playwright/test';

/**
 * A section header's "Add widget" control, which opens the Add widget side
 * panel directly, and the panel's first step: the widget catalogue.
 *
 * The catalogue has no default, so the widget is picked explicitly: Traces →
 * Line chart, the time-series widget the callers configure. The catalogue cards
 * are named "<group> <label>", because the Traces and Experiments groups both
 * offer a "Line chart".
 */
export async function openWidgetConfigDialog(page: Page, trigger: Locator): Promise<Locator> {
  return test.step('Open the Add widget panel and pick Traces → Line chart', async () => {
    await expect(trigger, 'exactly one Add widget control to drive').toHaveCount(1);
    await expect(
      trigger,
      'the Add widget control opens the panel directly, not a menu',
    ).not.toHaveAttribute('aria-haspopup', 'menu');

    await trigger.click();

    const panel = page.getByRole('dialog');
    await panel.waitFor({ state: 'visible' });

    const traceLine = panel.getByRole('button', { name: 'Traces Line chart', exact: true });
    await expect(traceLine, 'the catalogue offers exactly one Traces line chart').toHaveCount(1);
    await traceLine.click();

    await expect(
      panel.getByRole('button', { name: 'Add widget', exact: true }),
      'picking a widget moves the panel to its configuration',
    ).toBeVisible();
    return panel;
  });
}
