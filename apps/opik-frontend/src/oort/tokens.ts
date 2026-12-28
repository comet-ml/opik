const color = (name: string) => `hsl(var(--oort-${name}) / <alpha-value>)`;

// A class leaves out the word its utility already says: --oort-text-primary is
// text-oort-primary. "oort-" keeps the new classes apart from today's bg-primary
// and text-primary, which are brand blue.
const background = {
  "oort-primary": color("background-primary"),
  "oort-primary-hover": color("background-primary-hover"),
  "oort-primary-active": color("background-primary-active"),
  "oort-secondary": color("background-secondary"),
  "oort-secondary-hover": color("background-secondary-hover"),
  "oort-secondary-active": color("background-secondary-active"),
  "oort-subtle": color("background-subtle"),
};

const text = {
  "oort-primary": color("text-primary"),
  "oort-secondary": color("text-secondary"),
  "oort-placeholder": color("text-placeholder"),
  "oort-disabled": color("text-disabled"),
  "oort-brand": color("text-brand"),
  "oort-on-action": color("text-on-action"),
  "oort-status-error": color("status-error-text"),
  "oort-status-warning": color("status-warning-text"),
  "oort-status-success": color("status-success-text"),
};

const icon = {
  "oort-icon-primary": color("icon-primary"),
  "oort-icon-primary-hover": color("icon-primary-hover"),
  "oort-icon-primary-active": color("icon-primary-active"),
  "oort-icon-secondary": color("icon-secondary"),
  "oort-icon-secondary-hover": color("icon-secondary-hover"),
  "oort-icon-secondary-active": color("icon-secondary-active"),
  "oort-icon-brand": color("icon-brand"),
  "oort-icon-on-action": color("icon-on-action"),
  "oort-icon-on-color": color("icon-on-color"),
};

const border = {
  "oort-default": color("border-default"),
  "oort-default-hover": color("border-default-hover"),
  "oort-strong": color("border-strong"),
  "oort-strong-hover": color("border-strong-hover"),
  "oort-focus": color("border-focus"),
};

const action = {
  "oort-action-primary": color("action-primary"),
  "oort-action-primary-hover": color("action-primary-hover"),
  "oort-action-primary-active": color("action-primary-active"),
};

const status = {
  "oort-status-error": color("status-error-default"),
  "oort-status-warning": color("status-warning-default"),
  "oort-status-success": color("status-success-default"),
};

const mark = {
  "oort-status-error-mark": color("status-error-mark"),
  "oort-status-warning-mark": color("status-warning-mark"),
  "oort-status-success-mark": color("status-success-mark"),
  "oort-accent-cyan-mark": color("accent-cyan-mark"),
  "oort-accent-fuchsia-mark": color("accent-fuchsia-mark"),
  "oort-accent-lime-mark": color("accent-lime-mark"),
  "oort-accent-pink-mark": color("accent-pink-mark"),
  "oort-accent-teal-mark": color("accent-teal-mark"),
  "oort-accent-violet-mark": color("accent-violet-mark"),
  "oort-accent-yellow-mark": color("accent-yellow-mark"),
};

const tile = {
  "oort-status-error-tile": color("status-error-tile"),
  "oort-status-warning-tile": color("status-warning-tile"),
  "oort-status-success-tile": color("status-success-tile"),
  "oort-accent-cyan-tile": color("accent-cyan-tile"),
  "oort-accent-fuchsia-tile": color("accent-fuchsia-tile"),
  "oort-accent-lime-tile": color("accent-lime-tile"),
  "oort-accent-pink-tile": color("accent-pink-tile"),
  "oort-accent-teal-tile": color("accent-teal-tile"),
  "oort-accent-violet-tile": color("accent-violet-tile"),
  "oort-accent-yellow-tile": color("accent-yellow-tile"),
};

const chart = {
  "oort-chart-series-1": color("chart-series-1"),
  "oort-chart-series-2": color("chart-series-2"),
  "oort-chart-series-3": color("chart-series-3"),
  "oort-chart-series-4": color("chart-series-4"),
  "oort-chart-series-5": color("chart-series-5"),
  "oort-chart-series-6": color("chart-series-6"),
  "oort-chart-series-7": color("chart-series-7"),
  "oort-chart-error": color("chart-error"),
  "oort-chart-warning": color("chart-warning"),
  "oort-chart-success": color("chart-success"),
};

const chartGrid = {
  "oort-chart-grid": color("chart-grid"),
};

const focus = { "oort-focus": color("border-focus") };

export const OORT_COLORS = {
  backgroundColor: {
    ...background,
    ...action,
    ...status,
    ...mark,
    ...tile,
    ...chart,
    // For 1px lines drawn as a background, like Separator.
    "oort-border-default": color("border-default"),
  },
  textColor: { ...text, ...icon, ...mark },
  borderColor: { ...border, ...status, ...mark, ...chartGrid },
  ringColor: focus,
  ringOffsetColor: {
    "oort-background-primary": color("background-primary"),
  },
  outlineColor: focus,
  fill: { ...icon, ...status, ...mark, ...chart },
  stroke: { ...icon, ...status, ...mark, ...chart, ...chartGrid },
};
