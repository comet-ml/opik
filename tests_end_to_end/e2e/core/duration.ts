/**
 * What the UI renders for a duration in milliseconds.
 *
 * Mirrors `formatDuration` in `apps/opik-frontend/src/lib/date.ts`, which is
 * lodash `round(ms / 1000, precision)` followed by an `s`, where the precision
 * STEPS DOWN as the duration grows: 1 decimal above 100ms, 2 above 10ms, 3
 * otherwise. That step is the whole reason this exists rather than a template
 * literal — a p50 of 350ms renders `0.4s`, not `0.35s`, and a spec comparing a
 * card against the API's raw milliseconds has to apply the same rounding the
 * page did or it is asserting against a string the app never produces.
 *
 * The sibling of `core/money.ts`, and here for the same reason: the arithmetic
 * is the app's, so it belongs in one place rather than being re-derived by each
 * spec that reads a rendered duration.
 */

/**
 * lodash's `round(value, precision)`, which is not `Math.round(v * 10 ** p) / 10 ** p`.
 *
 * lodash shifts the decimal exponent in the number's STRING form. The two
 * disagree exactly at the halfway points a rounded duration lands on — the
 * binary product of a multiply can fall a hair under `.5` and round down where
 * lodash rounds up — so the shift is reproduced rather than approximated.
 *
 * Split on `e` rather than appended to the literal, so a value JS stringifies
 * in exponential form shifts instead of becoming NaN.
 */
const roundToPrecision = (value: number, precision: number): number => {
  const [mantissa, exponent] = `${value}e`.split('e');
  const shifted = Math.round(Number(`${mantissa}e${Number(exponent || '0') + precision}`));
  return Number(`${shifted}e-${precision}`);
};

/**
 * How many decimals `formatMillisecondsAsSeconds` keeps for `milliseconds`.
 *
 * Exported so a spec can say in its own assertion message which branch it is
 * exercising: a seed whose durations all sit in one band would not notice the
 * step at all.
 */
export const durationPrecision = (milliseconds: number): number =>
  milliseconds > 100 ? 1 : milliseconds > 10 ? 2 : 3;

/**
 * The exact string `formatDuration` renders for `milliseconds`, for an
 * `{ exact: true }` text lookup or an equality assertion against a card.
 *
 * Exact matters: `0.4s` must not pass for `0.45s`, and trailing zeros are
 * dropped by JS number formatting, so 400ms reads as `0.4s` and 1000ms as `1s`.
 *
 * Throws rather than returning the app's `NA` for a missing value: a caller
 * holding `null` has not read a duration, and the honest assertion in that case
 * is that the API returned one — not a comparison against a placeholder that
 * would also match a card the product failed to populate.
 */
export const displayedDuration = (milliseconds: number): string => {
  if (!Number.isFinite(milliseconds)) {
    throw new Error(
      `displayedDuration(${milliseconds}): formatDuration renders "NA" for an absent or ` +
        'non-finite duration. Assert the API returned a duration instead.',
    );
  }
  return `${roundToPrecision(milliseconds / 1000, durationPrecision(milliseconds))}s`;
};
