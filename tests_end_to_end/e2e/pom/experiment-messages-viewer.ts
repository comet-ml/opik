import { expect, test, type Locator } from '@playwright/test';

/**
 * Readers for the shared `ExperimentMessagesViewer` — the conversation view both
 * experiment sidebars render (opik#9888, OPIK-9447).
 *
 * Shared rather than written once per POM because it is literally one component
 * with two call sites: `CompareExperimentsViewer` mounts it for a dataset-method
 * experiment's row-detail panel and `ExperimentRunOutput` for the
 * evaluation-suite item sidebar, and both were given the same hidden-keys hint
 * and the same labelled raw toggle in the same change. Two copies of these
 * locators is how the two panels quietly stop agreeing about what the hint is.
 *
 * Every function takes the COLUMN it should read inside, because that is the
 * part the two panels genuinely differ on: the compare panel heads its columns
 * with an `h2` and the suite sidebar with an `h4`. Resolving the column stays
 * with each POM; reading the viewer inside it lives here.
 */

/** The hint's opening phrase — static, non-i18n product copy. */
export const HIDDEN_KEYS_PHRASE = 'Also in the output, not shown here:';

/**
 * The hidden-keys hint's container element inside one column.
 *
 * It has to be the CONTAINER, not the text: since 35fdb8d every part of the
 * sentence sits in its own `<span>` (so a page translator cannot break React's
 * reconciliation of the key list), and Playwright's text engine resolves to the
 * smallest element DIRECTLY holding the matched text — so a `getByText(...)`
 * read returns the opening phrase alone and reports the key names missing on a
 * perfectly healthy build.
 *
 * Matched on that opening phrase because the hint carries no role, no label and
 * no test id; a `data-testid` on it would be the better handle and should
 * replace this when one can be added. The key list itself is deliberately a
 * wildcard: baking the expected keys into the LOCATOR would turn a leaked or a
 * dropped key into "element not found" instead of a named value mismatch.
 */
export function hiddenKeysHint(column: Locator): Locator {
  return column.locator('div', {
    hasText: new RegExp(`^\\s*${HIDDEN_KEYS_PHRASE} .*Use the raw view to see them\\.\\s*$`),
  });
}

/** The hidden-keys hint in one column, as one whole string. */
export async function readHiddenKeysHint(column: Locator, where: string): Promise<string> {
  return test.step(`read the hidden-keys hint in the ${where} column`, async () => {
    const hint = hiddenKeysHint(column);
    await expect(hint, `exactly one hidden-keys hint in the ${where} column`).toHaveCount(1);
    // `textContent`, not `innerText`: the sentence is a run of inline spans and
    // the separators between the key names are spans of their own, so the exact
    // string is what has to be compared.
    return ((await hint.textContent()) ?? '').trim();
  });
}

/**
 * Assert a column raises no hidden-keys hint at all.
 *
 * Matched on the opening phrase alone rather than through {@link hiddenKeysHint},
 * deliberately: a hint that rendered its keys but lost its closing sentence
 * would not match that locator, and an absence claim has to fail on a hint in
 * ANY shape — including the index-keyed `0`, `1`, … one that `omit` over an
 * array used to produce.
 */
export async function expectNoHiddenKeysHint(column: Locator, where: string): Promise<void> {
  await test.step(`no hidden-keys hint in the ${where} column`, async () => {
    await expect(
      column,
      `the ${where} column must name no hidden output keys`,
    ).not.toContainText(HIDDEN_KEYS_PHRASE);
  });
}

/** Which way the raw toggle will flip, which is also its accessible name. */
export type RawToggleLabel = 'Show raw output' | 'Show as messages';

/**
 * The raw/messages toggle inside one column.
 *
 * Addressed by its accessible name, which opik#9888 gave it (an `aria-label`
 * mirroring the tooltip, in both panels). The label says which way it will flip,
 * so it is also a readable assertion on the mode currently on screen.
 */
export function rawToggle(column: Locator, label: RawToggleLabel): Locator {
  return column.getByRole('button', { name: label, exact: true });
}

/**
 * The message bubbles' role headings inside one column, in document order.
 *
 * `PrettyLLMMessage.Header` is an accordion trigger, which Radix wraps in an
 * `h3`, so a bubble's role is readable as a heading rather than through the icon
 * or the styling that carries it visually. Neither panel renders a level-3
 * heading for anything else — their own section headings are `h2`/`h4` and the
 * collapsible sections beside them (Attachments, Feedback scores, Comments) are
 * buttons — so a level-3 heading inside a column is a message and nothing else.
 */
export function messageRoleHeadings(column: Locator): Locator {
  return column.getByRole('heading', { level: 3 });
}

/**
 * CodeMirror's own line elements inside one column — the raw JSON/YAML view.
 *
 * A class selector is the house's last resort and it is used here because
 * CodeMirror exposes neither a role nor a test id for a rendered line. Exposed
 * as a locator so a caller can assert a COUNT: zero is what pins the
 * leftover-JSON block opik#9888 removed to being gone, rather than merely
 * unasserted.
 */
export function codeLines(column: Locator): Locator {
  return column.locator('.cm-line');
}

/** One column's rendered code lines, trimmed and without the blanks. */
export async function readCodeLines(column: Locator, where: string): Promise<string[]> {
  return test.step(`read the code lines in the ${where} column`, async () => {
    const lines = codeLines(column);
    // Waited for before reading: a block that has not rendered yet and one that
    // rendered empty are the same DOM, and reading the second as the first
    // reports "every line disappeared" — which is exactly the claim callers come
    // here to make.
    await expect(lines.first(), `the code block in the ${where} column`).toBeVisible();
    return (await lines.allInnerTexts()).map((line) => line.trim()).filter((l) => l !== '');
  });
}
