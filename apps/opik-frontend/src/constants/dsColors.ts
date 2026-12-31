// color-mix keeps bg-ds-primary/50 working. With a plain var(), Tailwind can't add
// opacity to a hex value and drops the class without an error.
const color = (name: string) =>
  `color-mix(in srgb, var(--ds-${name}) calc(<alpha-value> * 100%), transparent)`;

// A class leaves out the word its utility already says: --ds-text-primary is
// text-ds-primary. "ds-" keeps the new classes apart from today's bg-primary and
// text-primary, which are brand blue.
const background = {
  "ds-primary": color("background-primary"),
  "ds-primary-hover": color("background-primary-hover"),
  "ds-primary-active": color("background-primary-active"),
  "ds-secondary": color("background-secondary"),
  "ds-secondary-hover": color("background-secondary-hover"),
  "ds-secondary-active": color("background-secondary-active"),
  "ds-tertiary": color("background-tertiary"),
  "ds-subtle": color("background-subtle"),
  "ds-inverse": color("background-inverse"),
};

const text = {
  "ds-primary": color("text-primary"),
  "ds-secondary": color("text-secondary"),
  "ds-placeholder": color("text-placeholder"),
  "ds-disabled": color("text-disabled"),
  "ds-brand": color("text-brand"),
  "ds-on-action": color("text-on-action"),
  "ds-on-inverse": color("background-primary"),
  "ds-status-error": color("status-error-text"),
  "ds-status-warning": color("status-warning-text"),
  "ds-status-success": color("status-success-text"),
};

const icon = {
  "ds-icon-primary": color("icon-primary"),
  "ds-icon-primary-hover": color("icon-primary-hover"),
  "ds-icon-primary-active": color("icon-primary-active"),
  "ds-icon-secondary": color("icon-secondary"),
  "ds-icon-secondary-hover": color("icon-secondary-hover"),
  "ds-icon-secondary-active": color("icon-secondary-active"),
  "ds-icon-brand": color("icon-brand"),
  "ds-icon-on-action": color("icon-on-action"),
  "ds-icon-on-color": color("icon-on-color"),
};

const border = {
  "ds-default": color("border-default"),
  "ds-default-hover": color("border-default-hover"),
  "ds-strong": color("border-strong"),
  "ds-strong-hover": color("border-strong-hover"),
  "ds-focus": color("border-focus"),
};

const action = {
  "ds-action-primary": color("action-primary"),
  "ds-action-primary-hover": color("action-primary-hover"),
  "ds-action-primary-active": color("action-primary-active"),
};

const status = {
  "ds-status-error": color("status-error-default"),
  "ds-status-warning": color("status-warning-default"),
  "ds-status-success": color("status-success-default"),
};

const mark = {
  "ds-status-error-mark": color("status-error-mark"),
  "ds-status-warning-mark": color("status-warning-mark"),
  "ds-status-success-mark": color("status-success-mark"),
  "ds-accent-cyan-mark": color("accent-cyan-mark"),
  "ds-accent-fuchsia-mark": color("accent-fuchsia-mark"),
  "ds-accent-lime-mark": color("accent-lime-mark"),
  "ds-accent-pink-mark": color("accent-pink-mark"),
  "ds-accent-teal-mark": color("accent-teal-mark"),
  "ds-accent-violet-mark": color("accent-violet-mark"),
  "ds-accent-yellow-mark": color("accent-yellow-mark"),
};

const tile = {
  "ds-status-error-tile": color("status-error-tile"),
  "ds-status-warning-tile": color("status-warning-tile"),
  "ds-status-success-tile": color("status-success-tile"),
  "ds-accent-cyan-tile": color("accent-cyan-tile"),
  "ds-accent-fuchsia-tile": color("accent-fuchsia-tile"),
  "ds-accent-lime-tile": color("accent-lime-tile"),
  "ds-accent-pink-tile": color("accent-pink-tile"),
  "ds-accent-teal-tile": color("accent-teal-tile"),
  "ds-accent-violet-tile": color("accent-violet-tile"),
  "ds-accent-yellow-tile": color("accent-yellow-tile"),
};

const chart = {
  "ds-chart-series-1": color("chart-series-1"),
  "ds-chart-series-2": color("chart-series-2"),
  "ds-chart-series-3": color("chart-series-3"),
  "ds-chart-series-4": color("chart-series-4"),
  "ds-chart-series-5": color("chart-series-5"),
  "ds-chart-series-6": color("chart-series-6"),
  "ds-chart-series-7": color("chart-series-7"),
  "ds-chart-error": color("chart-error"),
  "ds-chart-warning": color("chart-warning"),
  "ds-chart-success": color("chart-success"),
};

const chartGrid = {
  "ds-chart-grid": color("chart-grid"),
};

const focus = { "ds-focus": color("border-focus") };

export const DS_COLORS = {
  backgroundColor: {
    ...background,
    ...action,
    ...status,
    ...mark,
    ...tile,
    ...chart,
    "ds-status-error-text": color("status-error-text"),
    // For 1px lines drawn as a background, like Separator.
    "ds-border-default": color("border-default"),
  },
  textColor: { ...text, ...icon, ...mark },
  borderColor: { ...border, ...status, ...mark, ...chartGrid },
  ringColor: focus,
  ringOffsetColor: {
    "ds-background-primary": color("background-primary"),
  },
  outlineColor: focus,
  fill: { ...icon, ...status, ...mark, ...chart },
  stroke: { ...icon, ...status, ...mark, ...chart, ...chartGrid },
};
