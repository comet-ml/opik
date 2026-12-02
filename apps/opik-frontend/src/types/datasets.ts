import { TRACE_VISIBILITY_MODE, TraceFeedbackScore } from "@/types/traces";
import {
  AggregatedDuration,
  AggregatedFeedbackScore,
  DYNAMIC_COLUMN_TYPE,
  UsageData,
} from "@/types/shared";
import { CommentItems } from "./comment";
import { RunStatus, ExecutionPolicy } from "./test-suites";

export type { ExecutionPolicy };
export type DatasetListType = "dataset" | "test_suite";

export interface Dataset {
  id: string;
  project_id?: string;
  name: string;
  description?: string;
  dataset_items_count: number;
  experiment_count: number;
  most_recent_experiment_at: string;
  last_created_experiment_at: string;
  most_recent_optimization_at: string;
  last_created_optimization_at: string;
  optimization_count: number;
  type?: DATASET_TYPE;
  tags?: string[];
  created_at: string;
  last_updated_at: string;
  status?: DATASET_STATUS;
  latest_version?: Pick<
    DatasetVersion,
    "id" | "version_hash" | "version_name" | "tags" | "change_description"
  >;
}

export interface DatasetVersion {
  id: string;
  dataset_id: string;
  version_hash: string;
  version_name?: string;
  items_total: number;
  items_added: number;
  items_modified: number;
  items_deleted: number;
  change_description?: string;
  metadata?: Record<string, unknown>;
  tags?: string[];
  evaluators?: Evaluator[];
  execution_policy?: ExecutionPolicy;
  created_at: string;
  created_by: string;
  last_updated_at: string;
  last_updated_by: string;
}

export enum DATASET_TYPE {
  DATASET = "dataset",
  // TODO: OPIK-5795 - migrate DB value from 'evaluation_suite' to 'test_suite'
  TEST_SUITE = "evaluation_suite",
}

export enum DATASET_STATUS {
  unknown = "unknown",
  processing = "processing",
  completed = "completed",
  failed = "failed",
}

export enum DATASET_ITEM_SOURCE {
  manual = "manual",
  trace = "trace",
  span = "span",
  sdk = "sdk",
}

export enum DATASET_ITEM_DRAFT_STATUS {
  unchanged = "unchanged",
  added = "added",
  edited = "edited",
  // deleted items are filtered out, not shown
}

export type JsonUploadFormat = "json" | "jsonl";

export interface Evaluator {
  name: string;
  type: string;
  config: Record<string, unknown>;
}

export interface DatasetItem {
  id: string;
  data: object;
  source: DATASET_ITEM_SOURCE;
  trace_id?: string;
  span_id?: string;
  tags?: string[];
  description?: string;
  evaluators?: Evaluator[];
  execution_policy?: ExecutionPolicy;
  created_at: string;
  last_updated_at: string;
}

export interface DatasetItemWithDraft extends DatasetItem {
  draftStatus?: DATASET_ITEM_DRAFT_STATUS;
  tempId?: string;
}

export interface DatasetItemColumn {
  name: string;
  types: DYNAMIC_COLUMN_TYPE[];
}

export interface ExperimentOutputColumn {
  id: string;
  name: string;
  types: DYNAMIC_COLUMN_TYPE[];
}

// The backend keeps the link to a deleted prompt but omits its name, commit
// and version number.
export interface ExperimentPromptVersion {
  id: string;
  commit?: string;
  version_number?: string;
  prompt_id: string;
  prompt_name?: string;
}

export enum EXPERIMENT_TYPE {
  REGULAR = "regular",
  TRIAL = "trial",
  MINI_BATCH = "mini-batch",
  MUTATION = "mutation",
}

export enum EXPERIMENT_STATUS {
  COMPLETED = "completed",
  CANCELLED = "cancelled",
  RUNNING = "running",
  FAILED = "failed",
}

export enum EVALUATION_METHOD {
  DATASET = "dataset",
  // TODO: OPIK-5795 - migrate DB value from 'evaluation_suite' to 'test_suite'
  TEST_SUITE = "evaluation_suite",
}

export interface Experiment {
  id: string;
  dataset_id: string;
  dataset_name: string;
  dataset_version_summary?: Pick<
    DatasetVersion,
    "id" | "version_hash" | "version_name" | "tags" | "change_description"
  >;
  project_id?: string;
  project_name?: string;
  optimization_id?: string;
  type: EXPERIMENT_TYPE;
  evaluation_method?: EVALUATION_METHOD;
  status: string;
  metadata?: object;
  name: string;
  tags?: string[];
  feedback_scores?: AggregatedFeedbackScore[];
  experiment_scores?: AggregatedFeedbackScore[];
  duration?: AggregatedDuration;
  // @deprecated
  prompt_version?: ExperimentPromptVersion;
  prompt_versions?: ExperimentPromptVersion[];
  trace_count: number;
  pass_rate?: number;
  passed_count?: number;
  total_count?: number;
  total_estimated_cost?: number;
  total_estimated_cost_avg?: number;
  assertion_scores?: AssertionScoreAverage[];
  created_at: string;
  last_updated_at: string;
  finished_at?: string | null;
  comments?: CommentItems;
}

export interface TestSuiteExperiment extends Experiment {
  evaluation_method: EVALUATION_METHOD.TEST_SUITE;
  pass_rate: number;
  passed_count: number;
  total_count: number;
  assertion_scores: AssertionScoreAverage[];
}

export interface ExperimentItem {
  id: string;
  experiment_id: string;
  dataset_item_id: string;
  trace_id?: string;
  trace_visibility_mode?: TRACE_VISIBILITY_MODE;
  input: object;
  output: object;
  feedback_scores?: TraceFeedbackScore[];
  duration?: number;
  usage?: UsageData;
  total_estimated_cost?: number;
  comments?: CommentItems;
  created_at: string;
  last_updated_at: string;
  status?: RunStatus;
  assertion_results?: AssertionResult[];
  execution_policy?: ExecutionPolicy;
}

export interface AssertionResult {
  value: string;
  passed: boolean;
  reason?: string;
  /** Where the assertion came from. "generated" means the agent wrote it. */
  source?: string;
}

export interface AssertionScoreAverage {
  name: string;
  value: number;
}

export interface ExperimentRunSummary {
  passed_runs: number;
  total_runs: number;
  status: RunStatus;
}

export interface ExperimentsCompare extends DatasetItem {
  experiment_items: ExperimentItem[];
  run_summaries_by_experiment?: Record<string, ExperimentRunSummary>;
}

export interface ExperimentsAggregations {
  experiment_count: number;
  trace_count: number;
  total_estimated_cost?: number;
  total_estimated_cost_avg?: number;
  pass_rate_avg?: number;
  passed_count_sum?: number;
  total_count_sum?: number;
  duration?: AggregatedDuration;
  feedback_scores?: AggregatedFeedbackScore[];
  experiment_scores?: AggregatedFeedbackScore[];
}

export interface ExperimentsGroupNode {
  label?: string;
  groups?: Record<string, ExperimentsGroupNode>;
}

export interface ExperimentsGroupNodeWithAggregations {
  label?: string;
  aggregations?: ExperimentsAggregations;
  groups?: Record<string, ExperimentsGroupNodeWithAggregations>;
}

export interface DatasetExpansionRequest {
  model: string;
  sample_count: number;
  preserve_fields?: string[];
  variation_instructions?: string;
  custom_prompt?: string;
}

export interface DatasetExpansionResponse {
  generated_samples: DatasetItem[];
  model: string;
  total_generated: number;
  generation_time: string;
}

export enum DATASET_EXPORT_STATUS {
  PENDING = "PENDING",
  PROCESSING = "PROCESSING",
  COMPLETED = "COMPLETED",
  FAILED = "FAILED",
}

export interface DatasetExportJob {
  id: string;
  dataset_id: string;
  dataset_name?: string;
  status: DATASET_EXPORT_STATUS;
  file_path?: string;
  download_url?: string;
  error_message?: string;
  created_at: string;
  last_updated_at: string;
  expires_at?: string;
  viewed_at?: string;
  created_by?: string;
  last_updated_by?: string;
}
