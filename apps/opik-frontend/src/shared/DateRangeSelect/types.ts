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
  // Names a ready-made range, so it is still recognised after its dates have moved on.
  preset?: DateRangePreset;
};

export type DateRangeSerializedValue = DateRangePreset | string;
