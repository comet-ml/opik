import type { Library, ViewInputs } from "opik-genui/view";

export type ViewAuthor = "user" | "ollie" | "agent";

export interface ViewVersion {
  view_id: string;
  version: number;
  author: ViewAuthor;
  summary?: string;
  type: "html";
  engine_version: number;
  inputs: ViewInputs;
  libraries?: Library[];
  html: string;
  created_at: string;
  created_by: string;
}

export interface ViewVersionSummary {
  version: number;
  author: ViewAuthor;
  summary?: string;
  created_at: string;
  created_by: string;
}

export interface ViewVersionPage {
  content: ViewVersionSummary[];
  page: number;
  size: number;
  total: number;
}
