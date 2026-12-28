export type DateRangePreset =
  | "past24hours"
  | "past3days"
  | "past7days"
  | "past30days"
  | "past60days"
  | "alltime";

export type DateRangeValue = {
  from: Date;
  to: Date;
  // Set only on a ready-made range. Picked dates never carry it, even when they match one.
  preset?: DateRangePreset;
};

export type DateRangeSerializedValue = DateRangePreset | string;
