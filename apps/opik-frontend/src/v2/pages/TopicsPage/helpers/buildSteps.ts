// The backend reports no build stage, so the first build's steps follow the time since it started: reading takes a
// few seconds, the next two steps about 5 minutes each, and the last one stays active until the build ends.
const READ_STEP_MS = 6_000;
const STEP_MS = 5 * 60 * 1000;
const STEP_STARTS_MS = [
  0,
  READ_STEP_MS,
  READ_STEP_MS + STEP_MS,
  READ_STEP_MS + 2 * STEP_MS,
];

// The active step (0-based) after `elapsedMs`, and the time until the next one starts (none on the last step).
export const getBuildStep = (elapsedMs: number) => {
  const step = Math.max(
    0,
    STEP_STARTS_MS.filter((start) => elapsedMs >= start).length - 1,
  );
  const next = STEP_STARTS_MS[step + 1];
  return { step, msToNext: next === undefined ? undefined : next - elapsedMs };
};
