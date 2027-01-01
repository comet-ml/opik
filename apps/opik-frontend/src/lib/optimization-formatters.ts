export const formatAsPercentage = (value: number): string => {
  const clamped = Math.max(0, Math.min(1, Number.isFinite(value) ? value : 0));
  return `${Math.round(clamped * 100)}%`;
};

export const formatAsDuration = (seconds: number): string => {
  // Round before picking the unit, so 119.7 shows as "2m" and not "1m 60s"
  const milliseconds = Math.round(seconds * 1000);
  if (milliseconds < 1000) {
    return `${milliseconds}ms`;
  }
  const roundedSeconds = Number(seconds.toFixed(1));
  if (roundedSeconds < 60) {
    return `${roundedSeconds}s`;
  }
  const totalSeconds = Math.round(seconds);
  const minutes = Math.floor(totalSeconds / 60);
  const remainingSeconds = totalSeconds % 60;
  return remainingSeconds > 0
    ? `${minutes}m ${remainingSeconds}s`
    : `${minutes}m`;
};

export const formatAsCurrency = (dollars: number): string => {
  if (dollars < 0.01) {
    return `$${dollars.toFixed(4)}`;
  }
  if (dollars < 1) {
    return `$${dollars.toFixed(3)}`;
  }
  return `$${dollars.toFixed(2)}`;
};
