import { randomBytes } from 'node:crypto';
import { gunzipSync } from 'node:zlib';
import { Opik } from 'opik';
import { loadEnvConfig } from '../../config/env.config';
import {
  pollSpanForFeedbackScore,
  pollTraceForFeedbackScore,
  type PollFeedbackScoreOpts,
} from './poll-feedback-score';
import {
  waitForTraceScoresSettled,
  type WaitForScoresSettledOpts,
} from './wait-for-scores-settled';
import {
  pollOptimizationStatus,
  type OptimizationStatus,
  type PollOptimizationStatusOpts,
} from './poll-optimization-status';

export type BackendClient = ReturnType<typeof makeBackendClient>;

/**
 * The response header the backend sets when it resolved an entity by name
 * through a workspace-wide search rather than inside the project the request
 * named — `RequestContext.WORKSPACE_FALLBACK_HEADER`, a deprecation notice.
 */
const WORKSPACE_FALLBACK_HEADER = 'X-Opik-Deprecation';

export interface ProjectRef {
  id: string;
  name: string;
}

/**
 * The Optimization Studio payload a seeded run carries, as `createOptimization`
 * takes it.
 *
 * Every field is required by the backend record (`OptimizationStudioConfig`),
 * so this is deliberately not a `Partial`: a seed that omitted `evaluation`
 * would be rejected with a 422 that reads as a fixture bug long after the fact.
 * `parameters` stay free-form `JsonNode` on both sides — the model parameters a
 * run saved are whatever its provider took.
 */
export interface StudioConfigSeed {
  datasetName: string;
  prompt: { messages: Array<{ role: string; content: string }> };
  llmModel: { model: string; parameters?: Record<string, unknown> };
  evaluation: { metrics: Array<{ type: string; parameters?: Record<string, unknown> }> };
  optimizer: { type: string; parameters?: Record<string, unknown> };
}

export interface DashboardRef {
  id: string;
  name: string;
  description: string;
}

/**
 * A dashboard read out of the `insights-views` collection — the project-scoped
 * one, as opposed to the workspace-scoped `DashboardRef` above.
 *
 * `projectId` and `scope` are carried rather than dropped because they are the
 * subject: a scoping assertion that only compared ids could not tell a view the
 * backend attached to the right project from one it attached to none.
 */
export interface InsightsViewRef {
  id: string;
  name: string;
  projectId: string | null;
  scope: string | null;
}

/**
 * One section of an insights view's stored `config`, as the project Dashboards
 * page reads it back.
 *
 * `widgetTitles` rather than the widgets themselves: what a copy-of-a-template
 * assertion needs to know is which widgets landed in which section and in what
 * order, and a title is the only part of a widget a reader of the page can also
 * see. `id` is carried because it is the subject of its own assertion — the copy
 * builder runs the template through `regenerateAllIds`, so a copy that kept the
 * template's `template-section-N` ids would be sharing ids with every other
 * copy in the workspace.
 */
export interface InsightsViewSectionRef {
  id: string;
  title: string;
  widgetTitles: string[];
}

/**
 * An insights view read back BY ID, with its stored `config` decoded.
 *
 * Separate from `InsightsViewRef`, which is what the list read returns: the list
 * carries no config, and a spec asserting what a widget-save actually persisted
 * has to read the sections. `type` is carried for the same reason `scope` is on
 * `InsightsViewRef` — the project page's view picker filters on
 * `type: multi_project`, so a copy stored with any other type exists but is
 * unreachable from the UI that made it.
 */
export interface InsightsViewDetail extends InsightsViewRef {
  type: string | null;
  sections: InsightsViewSectionRef[];
}

/**
 * One widget out of an insights view's stored `config`, with its `config`
 * handed back RAW.
 *
 * `InsightsViewSectionRef` above reduces a widget to its title, which is all a
 * "which widgets landed where" assertion needs. This is the other question: a
 * spec asserting what the dashboard auto-save actually wrote into one widget —
 * a table widget's `sorting` and `columnsWidth` — has to see the whole config
 * object, including the parts it expects to be untouched. Reducing it would
 * defeat the point: the failure worth catching is the auto-save dropping
 * `rows` or `version` while storing the sort correctly, and a mapper that only
 * kept the keys the spec names could not see that.
 *
 * So the config is `Record<string, unknown>` rather than a typed widget shape.
 * It is whatever the dashboards API stored, which is the subject, and a caller
 * compares it whole against what it seeded.
 */
export interface InsightsViewWidgetRef {
  id: string;
  type: string | null;
  title: string | null;
  config: Record<string, unknown>;
}

export interface DatasetRef {
  id: string;
  name: string;
  description: string | null;
}

/**
 * The answer to addressing a dataset by NAME (`POST /datasets/retrieve`), kept
 * as the status, the message and the resolved identity rather than as a
 * `DatasetRef | null`.
 *
 * Since opik#9659 a name is unique only within a project, so this lookup has
 * three distinct answers a caller has to be able to tell apart: it resolved
 * (200, with `id`), there is no such name (404), or the name exists in more than
 * one project and the server refuses to choose (409, with the message naming the
 * dataset). A helper that collapsed the last two into `null` — as
 * `findDatasetByName` does, by design, for its callers — cannot express the
 * refusal at all, and a spec using it would read "ambiguous" as "absent".
 *
 * `projectId` comes back because WHICH project's dataset was resolved is the
 * whole claim of a project-scoped lookup, and `workspaceFallback` because a
 * resolution that came from outside the named project announces itself only in
 * that header.
 */
export interface RetrievedDatasetRef {
  status: number;
  /** The backend's own `message`, or the raw body when it isn't JSON. */
  message: string;
  /** The resolved dataset's id — null on any non-200, never a placeholder. */
  id: string | null;
  /** The resolved dataset's `project_id` — null on any non-200. */
  projectId: string | null;
  /** The `X-Opik-Deprecation` notice, or null when the lookup did not fall back. */
  workspaceFallback: string | null;
}

export interface DatasetItemRef {
  id: string;
  data: Record<string, unknown>;
}

/**
 * One comparison row reduced to the join a paged read can scramble: the stable
 * dataset-item id, the `idx` its `data` carries, and the trace each compared
 * experiment reported against it.
 *
 * Separate from `DatasetItemRef` rather than an extra field on it because
 * `experiment_items` is the half `compareItemsPage` deliberately drops — that
 * helper exists to answer "which rows, and what did `truncate` do to their
 * data", and widening it would make every caller pay for a payload only a
 * pairing assertion reads.
 *
 * `idx` is nullable and `experimentItems` may be empty: a row that came back
 * without its `data.idx`, or with no experiment item at all, is exactly the
 * corruption a partition spec is looking for, so the shape states that the API
 * may omit them rather than letting a caller code around it.
 */
export interface ComparePairedRowRef {
  id: string;
  idx: number | null;
  experimentItems: Array<{ experimentId: string; traceId: string }>;
}

/**
 * One page of the compare read, projected to the two facts the all-experiments
 * mode decides: how many rows there are, and WHICH experiments composed them.
 *
 * Separate from `ComparePairedRowRef`, which carries the row → trace join. The
 * question here is the other one — the experiment SET the server resolved. In
 * all-experiments mode the caller never names it, so the only way to assert the
 * resolution is to read back every `experiment_id` that appears and compare it
 * against the experiments the seed created, by type.
 *
 * `experimentItemCounts` is the per-row width, kept because the exclusion rule
 * is visible in it too: a trial experiment wrongly resolved shows up as a row
 * carrying three results where every other row carries two, and a read asserted
 * only on the id SET would still see the same ids and pass.
 */
export interface CompareExperimentSetRef {
  total: number;
  ids: string[];
  experimentIds: string[];
  experimentItemCounts: number[];
}

/**
 * One row of `POST /v1/private/datasets/{id}/items/experiments/items/stream`,
 * the cursor-paged experiment-item read opik#9588 (OPIK-9047) added.
 *
 * Only the sort key and the identity triple, because what a cursor can get
 * wrong is which rows come back and in what order — not what is in them. The
 * stream orders by `(experiment_id, dataset_item_id, id)` DESC and resumes
 * strictly after the row whose `id` the caller echoes back, so those three
 * fields are exactly the state a resumption bug disturbs.
 *
 * Every field is typed non-null and the reader throws on a line missing any of
 * them, rather than modelling them as optional: a row that arrived without its
 * `experiment_id` cannot be placed in the order under test, and letting it
 * through as `undefined` would turn a corrupt line into a row that merely
 * sorted oddly.
 */
export interface DatasetExperimentItemStreamRowRef {
  id: string;
  experimentId: string;
  datasetItemId: string;
}

/**
 * One column the dataset-items endpoint derives from the stored items' keys —
 * the `columns` half of `GET /v1/private/datasets/{id}/items`, which no other
 * helper here keeps.
 *
 * `types` is the set of JSON types seen for that key across the version, and it
 * is carried rather than dropped because it is the only place the API says a
 * field is still a number (or still an object) after an edit elsewhere in the
 * record.
 */
export interface DatasetItemColumnRef {
  name: string;
  types: string[];
}

/**
 * A dataset item read back with its tags. Separate from `DatasetItemRef`
 * because a filter-scoped batch update is asserted on exactly which rows did
 * and did not gain a tag, so `tags` must be present on every row rather than
 * dropped by the mapper.
 */
export interface DatasetItemWithTagsRef {
  id: string;
  data: Record<string, unknown>;
  tags: string[];
}

/**
 * `TraceEnrichmentOptions` — which enriched fields the create-from-traces
 * endpoint writes alongside the always-present `input`/`expected_output`.
 *
 * Every flag is required rather than defaulted. The backend record holds
 * primitive booleans, so an omitted one arrives as `false`; a caller that meant
 * to ask for metadata and forgot would get a silently smaller item, which is
 * exactly the shape a field-mapping assertion compares against.
 */
export interface TraceEnrichmentOptions {
  includeSpans: boolean;
  includeTags: boolean;
  includeFeedbackScores: boolean;
  includeComments: boolean;
  includeUsage: boolean;
  includeMetadata: boolean;
}

/** `SpanEnrichmentOptions` — the same set minus `include_spans`, which a span has no notion of. */
export type SpanEnrichmentOptions = Omit<TraceEnrichmentOptions, 'includeSpans'>;

/**
 * A STREAMING `POST /v1/private/chat/completions` answer.
 *
 * The streaming branch of that endpoint answers 200 and then puts the outcome —
 * a completion or an error envelope — inside the event stream, so the HTTP
 * status says nothing about whether the call succeeded. Both halves are
 * therefore kept: `status` for the transport, `frames` for what the browser
 * would have read.
 */
export interface SseCompletionResult {
  /** The HTTP status. 200 whenever the request reached the proxy at all. */
  status: number;
  /**
   * Each `data:` payload, in the order the stream sent it, with `[DONE]` kept as
   * that literal string.
   *
   * Raw text rather than parsed JSON: the FIRST frame is the assertion for an
   * error — `ChunkedOutputHandlers.handleError` writes one envelope and then
   * closes — so the order is part of the contract, and `[DONE]` is not JSON.
   */
  frames: string[];
}

/** A raw REST answer, kept as status + message so a negative path can assert both. */
export interface RawApiResult {
  status: number;
  /** The backend's `message` field, or the raw body when it isn't JSON. */
  message: string;
  /**
   * The `Location` header, when the endpoint answers 201 with one. Creation
   * endpoints in this API return no body, so this is the only place the new
   * entity's id appears. Optional because the callers that only assert a
   * status code build this shape themselves and have no header to report.
   */
  location?: string | null;
  /**
   * The `X-Opik-Deprecation` header, which a name lookup sets when it resolved
   * the entity by a WORKSPACE-wide search after the project it was addressed in
   * turned out not to hold it (`RequestContext.setWorkspaceFallbackFor`).
   *
   * Carried for the same reason as `location`: it is part of the contract and
   * appears nowhere in the body. A fallback that silently stopped announcing
   * itself is how a deprecation gets removed without anyone having migrated —
   * so a spec about the fallback has to be able to read it, and to assert its
   * ABSENCE on a lookup that resolved inside the project it named.
   */
  workspaceFallback?: string | null;
}

/**
 * One model's curated row as `GET /v1/private/llm/models` serves it, reduced to
 * the `effort` parameter.
 *
 * This endpoint is the *catalog* — the same `llm-models-curated.yaml` data the
 * backend's own parameter gate reads through `registryService.curatedParamsOf`
 * since opik#8928 replaced the hardcoded `EFFORT_LEVELS_BY_MODEL_ID` map with
 * it. That is what makes it usable as an oracle rather than a second opinion:
 * a spec comparing the playground's effort control against this is comparing
 * the frontend's still-hardcoded `ANTHROPIC_MODEL_CAPABILITIES` against the
 * data the backend will actually enforce.
 *
 * `accepted: false` and `levels: []` are deliberately NOT collapsed into one
 * another. A row that refuses the parameter outright is a different fact from a
 * row that accepts it with no levels curated yet, and the gate answers them
 * with two different 400 messages — so a reader must be able to tell them
 * apart. `levels` is therefore only meaningful when `accepted` is true, and a
 * caller that needs it must assert `accepted` first.
 */
export interface LlmCatalogEffortRef {
  /** Whether the row admits `custom_parameters.output_config.effort` at all. */
  accepted: boolean;
  /** The curated levels, in catalog order. Empty when `accepted` is false. */
  levels: string[];
  /** The level the row declares as its default, absent when it curates none. */
  default: string | null;
}

/** One model of one provider in the curated catalog. */
export interface LlmCatalogModelRef {
  /** The provider model id — what a request's `model` field must name. */
  id: string;
  /**
   * The display label, when the row carries one. Nullable because only some
   * rows do: the eight dated/alias ids answer with no `label` at all, and a
   * caller matching the UI's model picker has to know that rather than compare
   * against the string `"undefined"`.
   */
  label: string | null;
  effort: LlmCatalogEffortRef;
}

/**
 * The body of a BLOCKING `POST /v1/private/chat/completions`, reduced to what a
 * spec about a provider path reads back.
 *
 * Only the blocking shape is modelled: a streamed call answers
 * `text/event-stream` and carries its usage on the final chunk, which is a
 * different contract and a different parse. The playground only ever sends
 * `stream: true`, so this is the half no UI assertion can reach.
 *
 * Every field is `| null` rather than optional for the reason the span shapes
 * give: a completion that came back with no `usage` block at all and one that
 * came back with an empty one are different answers, and a provider path that
 * stopped mapping the vendor's token counters must not read as one that mapped
 * them to nothing.
 */
export interface ChatCompletionRef {
  /** The model id the server echoes — the provider-qualified one it resolved. */
  model: string | null;
  /** `choices[0].message.content`, the assistant's whole reply. */
  content: string | null;
  /**
   * The usage counters, verbatim.
   *
   * Not summed or normalised here: a provider may report a `total_tokens`
   * LARGER than `prompt_tokens + completion_tokens` (Gemini bills thinking
   * tokens into the total and not into either half), so the relation between
   * them is the caller's claim to make about its own provider, not this
   * client's to assume.
   */
  usage: Record<string, number> | null;
}

/** One row of the dataset's Version history tab. */
export interface DatasetVersionRef {
  /**
   * The version's own row id — what the Version history table stamps as
   * `data-row-id`, what `POST /datasets/{id}/items/changes` wants as its
   * `base_version`, what the Playground's picker keys a selection on
   * (`datasetId::versionId`), and what `/experiments/execute` carries as
   * `dataset_version_id`. Distinct from `versionHash`, which is the content hash
   * the sidebar and the items endpoint address a version by; passing one where
   * the other is wanted is accepted-looking and wrong.
   *
   * Nullable for the same reason the hash is: the API marks it optional, and a
   * caller pinning a specific version has to assert it arrived rather than send
   * an absent id and read the answer as version-scoped.
   */
  id: string | null;
  versionName: string;
  /**
   * The version's content hash. Nullable because the API's own shape makes it
   * optional — a caller that needs it must assert it is there rather than
   * compare an absent value to another absent value and call that agreement.
   */
  versionHash: string | null;
  itemsTotal: number;
  itemsAdded: number;
  itemsModified: number;
  itemsDeleted: number;
  isLatest: boolean;
  /**
   * `change_description` — the "Version note" the Version history tab renders.
   *
   * `null` rather than `''` when the server sent none: a version committed with
   * no note and one whose note the writer composed are different answers, and
   * `TestSuite.sync` is the first SDK entry point that writes one of its own
   * ("Synced via SDK: 1 added, 1 updated, 1 deleted"). Defaulting an absent
   * note to the empty string would let a build that stopped writing it satisfy
   * a `toContain('')`-shaped assertion.
   */
  changeDescription: string | null;
}

/**
 * A version's execution policy, as the suite surfaces render it: the sheet's
 * meta block and the per-item Execution policy cell both format it as
 * "<passThreshold> of <runsPerItem> must pass".
 */
export interface ExecutionPolicyRef {
  passThreshold: number;
  runsPerItem: number;
}

/**
 * One version as `GET /v1/private/datasets/{id}/versions/hash/{hash}` answers
 * it — the read the version-records sidebar makes when a row is opened.
 *
 * A superset of `DatasetVersionRef`, which is the shape the *list* endpoint
 * answers and is mapped for the Version history tab's columns. This read is
 * kept separate rather than folded into that mapper because what the sidebar
 * needs from it is the suite half — `assertionNames` and `executionPolicy` —
 * which the version table has no column for, and because the two are different
 * endpoints that are allowed to disagree.
 *
 * `versionHash` is not nullable here: the caller addressed the version BY its
 * hash, so a response that came back without one is a response about something
 * else. `executionPolicy` is `null` only where the version genuinely carries
 * none (a plain dataset), never defaulted — the sheet renders an em dash there,
 * and a `{0, 0}` stand-in would read as a real policy.
 */
export interface DatasetVersionDetailRef {
  id: string;
  versionName: string;
  versionHash: string;
  itemsTotal: number;
  itemsAdded: number;
  itemsModified: number;
  itemsDeleted: number;
  isLatest: boolean;
  /**
   * The suite-level assertion names, derived the same way the FE's
   * `extractAssertions` does — the `schema[].name` list of the FIRST evaluator,
   * and only when that evaluator is an `llm_judge`. Mirroring the FE's rule
   * rather than flattening every evaluator is deliberate: what the sheet's
   * "Suite assertions" block shows is what this returns, so a spec asserting
   * the two agree has to compute it the same way.
   */
  assertionNames: string[];
  executionPolicy: ExecutionPolicyRef | null;
}

/**
 * One item as of a particular version — the rows the version sidebar's table
 * renders.
 *
 * `assertionNames` and `executionPolicy` are the per-item suite overrides, and
 * `executionPolicy: null` is the load-bearing case rather than a gap: the
 * sidebar renders an item with no policy of its own in grey, showing the
 * SUITE's policy instead, so a spec asserting which rows inherit needs the
 * absence itself.
 */
export interface VersionedDatasetItemRef {
  id: string;
  data: Record<string, unknown>;
  assertionNames: string[];
  executionPolicy: ExecutionPolicyRef | null;
  /**
   * The item's own `description` — its name in the Test cases table.
   *
   * `null` for an item that carries none, never `''`: `TestSuite.sync`'s edit
   * payload sends `description` unconditionally, so "the edit cleared it" and
   * "the edit never reached it" are the two answers a sync spec is telling
   * apart, and they would collapse into one if an absent value were defaulted.
   */
  description: string | null;
}

/** One page of `GET /v1/private/datasets/{id}/items`, version-scoped or not. */
export interface VersionedDatasetItemPage {
  /** The server's own count, which is what the sidebar's pagination reads. */
  total: number;
  /** Dynamic data column names, sorted — the sheet's data columns come from these. */
  columns: string[];
  items: VersionedDatasetItemRef[];
}

/**
 * The computed summary the datasets list attaches to each row.
 *
 * None of these values is stored on the dataset: the backend derives each from
 * a separate lookup and zips them onto the row. That makes the failure
 * mode a mis-attribution — a real number belonging to a different dataset —
 * which renders as a perfectly plausible row rather than an error, so nothing
 * here is defaulted. `null` appears only where the API genuinely answers null
 * (a dataset with no version, no experiment or no optimization yet); an absent
 * count throws in the mapper instead, because a `?? 0` would silently produce
 * exactly the value an empty-dataset assertion expects.
 *
 * `datasetItemsCount` in particular is the "Item count" column, and the backend
 * answers it two different ways in the same response: from the latest version's
 * `items_total` where there is one, and from a `count(DISTINCT id)` scan over
 * `dataset_items` where there is not. `latestVersionName` is what tells a test
 * which of the two a given row took — the enrichment falls back exactly when it
 * has no version to read `items_total` from.
 *
 * (One case the pair cannot distinguish: a version carrying the
 * `ITEMS_TOTAL_NOT_MIGRATED` sentinel also falls back while still reporting a
 * `latest_version`. It needs versions predating the `000046` backfill, so it is
 * not reachable on a current deployment.)
 */
export interface DatasetSummaryRef {
  id: string;
  name: string;
  datasetItemsCount: number;
  experimentCount: number;
  optimizationCount: number;
  latestVersionHash: string | null;
  /**
   * The latest version's *name*, alongside its hash above.
   *
   * Both are carried because they answer different questions: the hash is what
   * the list claims is latest (asserted against the dataset's own versions
   * endpoint), while the name is what tells a test which of the two ways the
   * backend counted `dataset_items_count` — `items_total` off the latest
   * version where there is one, a `count(DISTINCT id)` scan where there is not.
   */
  latestVersionName: string | null;
  /**
   * `max(experiment_items.last_updated_at)` over every experiment recorded
   * against the dataset — computed LIVE on each read, and with no experiment-type
   * filter, so a trial's items move it exactly as a regular run's do.
   */
  mostRecentExperimentAt: string | null;
  /**
   * The `datasets.last_created_experiment_at` column, which is a different fact
   * from `mostRecentExperimentAt` above and is allowed to disagree with it.
   *
   * Stored rather than computed, and REGULAR-only: `DatasetEventListener`
   * writes it when a regular experiment is created and recomputes it when
   * regular experiments are deleted, skipping trials and mini-batches entirely.
   * That makes it the one field a broken post-delete listener can leave
   * permanently wrong — the live figures above would re-derive themselves on the
   * next read no matter what the listener did, so a spec about the bookkeeping
   * (opik#8607) has to be able to read this one.
   */
  lastCreatedExperimentAt: string | null;
  mostRecentOptimizationAt: string | null;
}

/** The windowed stats one row of the Projects table renders. */
export interface ProjectStatsRef {
  projectId: string;
  traceCount: number | null;
  threadCount: number | null;
  errorCount: number | null;
  feedbackScores: Record<string, number>;
}

export interface ExperimentRefDetail {
  id: string;
  name: string;
  datasetId: string | null;
  /**
   * The project the experiment's traces were written to.
   *
   * Nullable because the wire genuinely makes it optional, and a caller that
   * cares has to assert the absence away rather than compare against a
   * substituted default. It is the field that says WHICH project a
   * `project_name` on the write resolved to — the whole subject of
   * `resolveProjectIdOrCreate` (opik#9161), and unobservable anywhere else: an
   * execute that created two projects for one name would still answer 202 with
   * the right number of experiments.
   */
  projectId: string | null;
}

/**
 * One row of the project-scoped experiments list, carrying the two fields the
 * Experiments page's Test suites / Datasets tabs are built out of.
 *
 * `evaluationMethod` is the field the tabs filter on server-side, and
 * `datasetVersionName` is `dataset_version_summary.version_name` — what the
 * tab's version column renders. Neither is on `ExperimentRefDetail`, and
 * neither is reachable through the pinned SDK's `findExperiments` projection.
 *
 * Both are `| null` rather than defaulted, because "the server sent no
 * evaluation method" and "the server sent no linked version" are exactly the
 * states a caller here is distinguishing — a `?? 'dataset'` would make an
 * experiment the backend had stopped classifying read as a correctly-classified
 * one, which is the regression a tab-partition assertion exists to catch.
 */
export interface ProjectExperimentRef {
  id: string;
  name: string;
  evaluationMethod: string | null;
  datasetId: string | null;
  datasetVersionName: string | null;
}

/** A page of {@link ProjectExperimentRef} plus the server's own total. */
export interface ProjectExperimentPage {
  /**
   * The server's `total`, which is NOT `experiments.length` — it counts every
   * match, not the page. A closed-set assertion wants both: the page to hold
   * the expected rows AND the total to say there are no others beyond it.
   */
  total: number;
  experiments: ProjectExperimentRef[];
}

/**
 * An experiment's lifecycle, read off `GET /v1/private/experiments/{id}`.
 *
 * `status` and `finishedAt` are the pair `/experiments/cancel` writes, and the
 * two counts are what a stopped run is read against: `datasetItemCount` is how
 * many of the dispatched items produced an experiment item, so
 * `totalItems - datasetItemCount` is how many the stop prevented.
 *
 * Every field is nullable because the wire genuinely omits each one in some
 * state (`finished_at` while a run may still produce items, `status` on a row
 * written before the column existed) — a caller asserts the absence away
 * rather than comparing against a substituted default.
 */
export interface ExperimentLifecycle {
  status: string | null;
  finishedAt: string | null;
  createdAt: string | null;
  datasetItemCount: number | null;
  traceCount: number | null;
}

export interface ExecutePromptSeed {
  model: string;
  messages: Array<{ role: string; content: string }>;
  /**
   * The per-variant experiment name (OPIK-3268). Omitted rather than sent as
   * null when absent, so a caller testing the auto-name fallback exercises the
   * same payload shape the Playground sends.
   */
  experimentName?: string;
}

/**
 * The `202` body of `/v1/private/experiments/execute`, plus the raw status so a
 * caller can assert a rejection without the call throwing first — the blank-name
 * `422` is part of this endpoint's contract, not a transport failure.
 */
export interface ExecuteExperimentsResult {
  status: number;
  message: string;
  /** Ordered by `promptIndex`, so `[i]` is the experiment for `prompts[i]`. */
  experiments: Array<{ experimentId: string; promptIndex: number }>;
  totalItems: number | null;
}

export interface TestSuiteRef {
  id: string;
  name: string;
  description: string | null;
}

export interface TestSuiteItemRef {
  id: string;
  data: Record<string, unknown>;
}

export interface FeedbackScoreRef {
  name: string;
  value: number;
  reason: string | null;
  source: string;
}

/**
 * One library prompt, as `GET /v1/private/prompts` answers — the prompt itself
 * rather than one of its commits.
 *
 * `templateStructure` is where "which TYPE did that save write" is observable:
 * the library list renders a badge, but `template_structure` is the field the
 * Playground's own load branches on, so a spec about a save writing the wrong
 * type has to read this. It is `string | null` and never defaulted for the same
 * reason `PromptVersionRef.versionNumber` is: a prompt the server sent no
 * structure for is a real answer, and collapsing it into `'text'` would make
 * the very regression a type assertion exists to catch pass on half the cases.
 * `versionCount` is `number | null` on the same grounds — an absent count is
 * not a count of zero.
 */
export interface LibraryPromptRef {
  id: string;
  name: string;
  templateStructure: string | null;
  versionCount: number | null;
}

/**
 * One commit of a prompt, as the versions endpoints answer.
 *
 * `versionNumber` is `string | null` and never defaulted: it is the `vN` label
 * the prompt page renders, and the backend sends null for a mask. Collapsing
 * that into a positional index is precisely the confusion a version-label
 * assertion exists to rule out.
 */
export interface PromptVersionRef {
  id: string;
  promptId: string;
  versionNumber: string | null;
  /**
   * The 8-character short id the backend assigns each commit — `null` when it
   * sent none, never defaulted, for the same reason `versionNumber` is not.
   *
   * Load-bearing for the save-dedup specs (opik#8923): when an unchanged save
   * is deduped the server answers with the EXISTING version rather than a new
   * one, and `id` plus `commit` are what say which version came back. A
   * comparison on `id` alone would also pass if the server minted a fresh
   * commit under a recycled id.
   */
  commit: string | null;
  template: string;
}

/**
 * One span reduced to what a cost assertion needs.
 *
 * `totalEstimatedCost` is `number | null` rather than `?? 0`: for a model whose
 * price the server resolved, an absent cost is a regression, and only the
 * caller knows whether it is asserting a price or the deliberate absence of one
 * (a model id the price table must NOT match). Defaulting here would erase that
 * difference before either could be checked.
 */
export interface SpanCostRef {
  id: string;
  name: string;
  model: string | null;
  provider: string | null;
  totalEstimatedCost: number | null;
  /**
   * The `usage` map as the backend stored it, so a cost assertion can first
   * prove the priced quantity really reached the server under the key the
   * calculator reads.
   *
   * Load-bearing for the cache-rate vectors: a seed whose
   * `original_usage.prompt_tokens_details.cached_tokens` key was dropped in
   * transit prices exactly like one that reported no cached tokens, so
   * "cached tokens bought no discount" and "no cached tokens were logged" are
   * the same observation until this is read back.
   *
   * Null, not `{}`, when the span carries no usage at all — an absent map and an
   * empty one are different answers.
   */
  usage: Record<string, number> | null;
  /**
   * `total_estimated_cost_version` — the price-table version the server stamped
   * when IT did the pricing, and absent when the cost did not come from the
   * table at all.
   *
   * This is the only field that tells a REPORTED cost apart from a computed
   * one, and the distinction is invisible in `totalEstimatedCost` alone: an
   * amount a provider billed and an amount Opik derived are the same number in
   * the same column. `OpenTelemetryMapper`'s COST outcome sets
   * `totalEstimatedCost` directly and stamps no version, so a blank version
   * beside a non-blank one on an otherwise-identical span is the backend saying
   * "I did not price this myself" — which is exactly what opik#9499 made
   * assertable. Without it, a regression that quietly re-priced a reported
   * amount back to Opik's own estimate would be indistinguishable from the
   * provider happening to agree.
   *
   * Null, never `''`: the column is NULL for a span nothing priced, and an
   * empty-string default would make "no version" and "version ''" the same
   * answer in a comparison that exists to tell two origins apart.
   */
  totalEstimatedCostVersion: string | null;
  /**
   * The span's `metadata` as the backend stored it.
   *
   * Carried on the COST shape because the currency a reported amount is
   * denominated in lands there rather than in a column of its own:
   * `gen_ai.usage.cost.currency` and `gen_ai.usage.cost.source` are METADATA
   * outcomes, while the amount beside them is a COST one. A reported cost whose
   * currency was dropped in transit is a figure with no unit — `$1.23` rendered
   * for an amount the provider billed in euros — and the amount alone cannot
   * see it.
   *
   * Null, not `{}`, for the reason `usage` is: a span carrying no metadata and
   * one carrying an empty object are different answers.
   */
  metadata: Record<string, unknown> | null;
}

/** A span reduced to the fields a cascade assertion needs: who it is, and whose it is. */
export interface SpanRef {
  id: string;
  name: string;
  traceId: string;
  parentSpanId: string | null;
}

/**
 * One span with every field an SDK tracker writes onto it.
 *
 * Distinct from the three narrower span shapes above, and deliberately so: a
 * spec about an `opik.integrations.*` tracker is asserting that ONE call
 * produced ONE span carrying a consistent set of facts — its type and tags, the
 * provider and model it recorded, the usage it mapped, the output it folded a
 * stream into, and the parent it attached itself to. `SpanRef` has the parent
 * but no payload, `SpanCostRef` has the model and usage but no parent or type,
 * and `getSpanPayload` has the type and output but needs an id the caller does
 * not have yet. Reading three shapes per span would also triple the requests
 * against a shared cloud workspace's rate limit.
 *
 * Every field is `| null` rather than optional for the reason the shapes above
 * give: an absent `usage` map and an empty one are different answers, and a
 * tracker that stopped recording a provider must not read as one that recorded
 * an empty string.
 */
export interface TrackedSpanRef {
  id: string;
  name: string;
  traceId: string;
  parentSpanId: string | null;
  type: string | null;
  tags: string[] | null;
  model: string | null;
  provider: string | null;
  usage: Record<string, number> | null;
  /**
   * The price the server resolved from `usage`, `model` and `provider`.
   *
   * Null, not 0, when nothing was resolved — a model the price table has no row
   * for and a model billed at zero are different answers, and a tracker that
   * mapped the provider's token counters onto the WRONG keys produces a span
   * that still prices, just at the wrong rate. A spec about a usage mapping
   * therefore wants the cost beside the counters: the counters say what was
   * recorded, the cost says what the recording was worth.
   */
  totalEstimatedCost: number | null;
  input: Record<string, unknown> | null;
  output: Record<string, unknown> | null;
  metadata: Record<string, unknown> | null;
  /**
   * The error the SDK stamped on this span, or null for a clean lifecycle.
   *
   * Carried here because a spec asserting a tracked call ended as a PARTIAL
   * SUCCESS needs the span's own answer, not just its trace's: the two are
   * written separately, so a decorator that blamed a consumer's exception on
   * the span it was reading would leave the trace clean and pass a
   * trace-only check.
   */
  errorInfo: { exceptionType: string; message: string | null } | null;
}

/**
 * One span of an OTLP export, in the vocabulary the caller thinks in: a name and
 * a flat attribute map.
 *
 * `attributes` is deliberately typed as a flat map of scalars rather than the
 * OTLP `KeyValue[]`/`AnyValue` shape. The protobuf envelope is protocol detail
 * that `postOtelSpans` owns; a fixture that had to spell `{ key, value: {
 * stringValue } }` per attribute would be describing the wire format instead of
 * the span under test, and the int-vs-string distinction that actually matters
 * here (usage counts must arrive as `intValue`, or `extractUsageField` skips
 * them) would be one more thing every call site could get wrong.
 */
export interface OtelSpanSeed {
  name: string;
  /**
   * Numbers are sent as OTLP `intValue`, strings as `stringValue`, and a value
   * wrapped in {@link otelDouble} as `doubleValue`.
   *
   * A float is reachable only through that marker, and that is not an
   * omission: every numeric attribute Opik reads off an OTel span is a token
   * count, and `extractUsageField` only reads `hasIntValue()`. The exception is
   * a reported cost — see {@link OtelDoubleAttribute}.
   */
  attributes: Record<string, OtelAttributeValue>;
  /**
   * Attributes whose OTLP `AnyValue` is stated in FULL, for the spans whose
   * subject is the encoding itself.
   *
   * A second map rather than a widening of `attributes`, which exists precisely
   * so a caller never spells the wire format. Both reasons the doc comment above
   * gives for hiding it still hold for every ordinary seed — and neither can
   * hold for a seed that is ABOUT the wire format: `{ arrayValue: { values: [
   * { intValue: '7' }, { boolValue: true } ] } }` and the JSON string `'[7,
   * true]'` are two different exports that must store the same value, and no
   * scalar vocabulary can express the first at all. Keeping them apart means
   * `attributes` stays unambiguous (a `number` is an `intValue`, always) instead
   * of becoming a union a reader has to disambiguate at every call site.
   *
   * Merged into one attribute list on the wire, so a key stated in both maps
   * would be exported twice and silently resolved by whichever the mapper read
   * last. `postOtelSpans` refuses that rather than letting it decide an
   * assertion.
   */
  anyValueAttributes?: Record<string, OtelAnyValue>;
}

/**
 * One OTLP `AnyValue` as proto3 JSON, every case the encoding has.
 *
 * Only the ingestion endpoint's own callers need this; see
 * `anyValueAttributes`. The three structured cases are the ones with no scalar
 * spelling, and the ones the backend's `toJsonNode` recurses through:
 *
 *  - `arrayValue` — a JSON array of ANY element type. Before opik#9911 every
 *    element was read with `getStringValue()`, so a typed array flattened to
 *    `[""]` per element rather than being rejected.
 *  - `kvlistValue` — a JSON object, last duplicate key winning. The shape the
 *    GenAI semantic conventions send `gen_ai.input.messages` and
 *    `gen_ai.output.messages` as.
 *  - `bytesValue` — base64 on the wire (proto3 JSON encodes `bytes` that way,
 *    the same reason `postOtelSpans` converts its ids), and base64 in storage.
 *
 * `intValue` carries a STRING for the reason `toOtelAnyValue` gives: proto3 JSON
 * represents int64 as a string, and a large count sent as a bare number
 * overflows silently. `doubleValue` is a real JSON number — it is a
 * proto3 `double`, which proto3 JSON does encode as a number.
 *
 * `VALUE_NOT_SET` is deliberately absent. It is a real case of the proto
 * (`{ key, value: {} }`, which the backend logs and skips), but an empty object
 * is assignable to far too much to be a useful member of this union — a caller
 * who means it should send `{}` cast at the call site, where the intent is
 * visible, rather than have every other member silently accept a typo.
 */
export type OtelAnyValue =
  | { stringValue: string }
  | { intValue: string }
  | { doubleValue: number }
  | { boolValue: boolean }
  | { bytesValue: string }
  | { arrayValue: { values: OtelAnyValue[] } }
  | { kvlistValue: { values: OtelKeyValue[] } };

/** One entry of an OTLP `kvlistValue`, or of a span's own attribute list. */
export interface OtelKeyValue {
  key: string;
  value: OtelAnyValue;
}

/**
 * One span of a `postOtelExport` export — the general OTLP shape, where the
 * span's own routing inputs are the subject rather than protocol detail.
 *
 * Deliberately NOT `OtelSpanSeed` with extra fields. That seed exists to write
 * spans onto a trace that already exists, so `postOtelSpans` sets
 * `opik.trace_id` on every span and mints one OTLP trace id for the batch. Both
 * of those are precisely what routing-by-attribute must be asserted WITHOUT:
 * an `opik.trace_id` pins the spans to a trace that already belongs to a
 * project, which is the project they would then land in whatever
 * `opik.project_name` says.
 */
export interface OtelExportSpanSeed {
  name: string;
  /**
   * Span-level attributes, `opik.project_name` among them when the span routes
   * itself. Sent through the same encoder as the resource attributes, so a
   * float needs the {@link otelDouble} marker here too.
   */
  attributes?: Record<string, OtelAttributeValue>;
  /**
   * This span's own OTLP trace id, as lowercase hex.
   *
   * Absent means the export's single shared id, which is what a real Collector
   * batch looks like. Stated per span when the spans of ONE export must land in
   * DIFFERENT projects: an Opik trace id is derived from the OTLP trace id
   * (`convertOtelIdToUUIDv7`), so same-id spans fanning out to several projects
   * collide on the per-project trace upsert and the loser is rejected with
   * `409 Project name and workspace name do not match the existing trace`,
   * losing its span. Giving each span its own id is the only way to make a
   * multi-project export deterministic — see the note in the spec.
   */
  otelTraceIdHex?: string;
}

/**
 * One span of a `postOtelResourceExport` export — the full OTLP envelope, where
 * the RESOURCE and the INSTRUMENTATION SCOPE above the span are the subject.
 *
 * A third span seed rather than a widening of either sibling, because the two
 * existing ones each flatten away a level this one has to drive.
 * `postOtelSpans` collapses the resource entirely (it sets no `resource` at all)
 * and takes one scope NAME with no version; `postOtelExport` carries resource
 * attributes but exactly one anonymous scope and no parent links. opik#9949
 * copies resource attributes and the scope onto every span of their own
 * scopeSpans block, so which level a value was sent at, and which block it was
 * sent in, is exactly what an assertion here turns on — a seed that cannot
 * express two scopes under one resource cannot tell a per-scope value from a
 * batch-wide one at all.
 */
export interface OtelResourceSpanSeed {
  name: string;
  /** This span's OWN attributes — the level that must beat the resource copy. */
  attributes?: Record<string, string | number>;
  /**
   * The `name` of this span's parent, within the same export.
   *
   * By seed name rather than by id because the ids are minted inside the
   * exporter: a caller spelling its own `spanId`s would be describing the
   * protocol again, which is the thing every seed here exists to avoid. The
   * exporter resolves the name and refuses one it cannot find.
   *
   * Load-bearing and not decoration. The trace an export mints takes its
   * metadata from the span with NO parent (`OpenTelemetryServiceImpl` filters
   * `parentSpanId() == null`, dedups by trace id and lets the first root win),
   * so a flat export of three parentless spans sharing one OTLP trace id makes
   * which span the trace copied a race. Naming a parent is what makes the
   * root — and therefore the trace's metadata — deterministic.
   */
  parentName?: string;
}

/** One instrumentation scope of a `postOtelResourceExport` resource, with its spans. */
export interface OtelResourceScopeSeed {
  /**
   * The scope name. Also what the service stores as `metadata.integration`, for
   * EVERY name and not only ones it recognises — and, unlike
   * `otel.scope.name`, taken batch-wide from the FIRST scope of the export. A
   * two-scope export is the only shape that can tell those two apart.
   */
  name?: string;
  /** The scope version, stored as `otel.scope.version`. Blank values are not copied. */
  version?: string;
  spans: OtelResourceSpanSeed[];
}

/** One `resourceSpans` block of a `postOtelResourceExport` export. */
export interface OtelResourceSeed {
  /**
   * The resource's attributes — service-wide facts a Collector sets once.
   *
   * Only the NAMESPACED ones outside the `opik.` prefix are copied into span
   * metadata (`isCopiedResourceAttribute`), so a flat key and an `opik.*` key
   * are both legitimate seeds whose expected outcome is absence.
   */
  attributes?: Record<string, string | number>;
  scopes: OtelResourceScopeSeed[];
}

/** One span of a project-scoped read, carrying what OTLP routing is asserted on. */
export interface ProjectSpanRef {
  id: string;
  name: string;
  /** The Opik trace the span was stored under — minted by the service here. */
  traceId: string;
}

/** One span of a `POST /v1/private/spans/batch` write. */
export interface SpanBatchSeed {
  /** Caller-minted so the seed knows the exact id set it wrote. Must be a UUIDv7. */
  id: string;
  traceId: string;
  name: string;
  /**
   * Defaults to `sdk`, which is what a seed almost always wants: the Logs page
   * filters every span read on `source = sdk`, and `SpanDAO` binds NULL when
   * the write omits it — so a span seeded without one is written, queryable by
   * id, and invisible in the view a UI spec is about to assert on.
   */
  source?: 'sdk' | 'experiment' | 'playground' | 'optimization';
  type?: 'general' | 'llm' | 'tool';
  /**
   * Parent of this span in the trace's span tree. Absent means a ROOT span, and
   * that is the distinction opik#8595 is about: post-cutover the column is
   * non-nullable, so a root's absent parent is stored as a zero-UUID sentinel
   * and mapped back to null on read. A batch that can only write children can
   * never seed the row whose read mapping is under test.
   */
  parentSpanId?: string;
  /**
   * The span's JSON `input` / `output` sections.
   *
   * Sent only when supplied, like `TraceBatchSeed`'s: a span with no `input`
   * key and one with an empty object are different rows, and `SpanDAO`'s
   * free-text search clause matches on both columns — so a seed that needs a
   * term to be findable in a span's payload (rather than only in its name) has
   * to put it here.
   */
  input?: TraceJsonSection;
  output?: TraceJsonSection;
  startTime?: Date;
  endTime?: Date;
  model?: string;
  provider?: string;
  /** Written through verbatim. See `totalEstimatedCost` for the cost counterpart. */
  usage?: Record<string, number>;
  /**
   * The span's `tags`, sent only when supplied.
   *
   * A breakdown on `tags` is the one group expression that is not a scalar
   * column: `arrayJoin(if(empty(s.tags), ['Unknown'], s.tags))` fans a span out
   * once per tag it carries, so a span with two tags is counted under both. That
   * overlap is the documented behaviour behind the tag-cost warning, and it is
   * only observable from a seed that can put more than one tag on a span.
   */
  tags?: string[];
  /**
   * The span's `total_estimated_cost`, supplied by the CLIENT rather than priced
   * by the server.
   *
   * The opposite choice from `createSpan`/`modelCostSpans`, and deliberately so.
   * Those exist to exercise server-side price resolution, where a client-supplied
   * cost would defeat the whole test. Here the subject is the arithmetic a cost
   * BREAKDOWN does over costs that already exist — `SpanDAO` stores an explicit
   * `total_estimated_cost` as given (`SpanDAO.java:2163`) rather than
   * recalculating — so an explicit cost is what makes the expected sums literals
   * in the spec instead of whatever the shipped price table happens to say this
   * week.
   *
   * A JS number, not a string: `JSON.stringify` emits the shortest exact decimal
   * text for these values (`0.1` -> `0.1`), and Jackson builds the BigDecimal
   * from that text, so the stored decimal is the one written here.
   */
  totalEstimatedCost?: number;
  /**
   * The span's `metadata` payload, sent only when supplied.
   *
   * Not decoration: the trace panel decides whether to COLLAPSE a span by
   * reading `metadata._opik.is_internal` (`spanVisibility.ts`), so the
   * hidden-by-default half of the tree is unreachable without writing it here.
   * Absent and `{}` are left distinct for the same reason `TraceBatchSeed` does.
   */
  metadata?: Record<string, unknown>;
  /** Set to make the span count toward the error rate. */
  errorInfo?: { exceptionType: string; message: string; traceback: string };
}

/**
 * One span as `GET /v1/private/spans` returns it, with the fields the
 * post-cutover read mapping can get wrong.
 *
 * `parentSpanId` is `null` for a root span — not absent, not a zero UUID. Null
 * and a sentinel are different answers, so the mapping is only observable if
 * the caller can tell them apart.
 *
 * `usage` and `totalEstimatedCost` are the loud half of opik#8595: the widening
 * to `Int64` fails at serialisation time, so a response carrying a span with
 * usage does not come back at all rather than coming back wrong.
 */
export interface SpanReadRef {
  id: string;
  name: string;
  parentSpanId: string | null;
  /** Null, not `{}`, when the span carries no usage — an absent map is not an empty one. */
  usage: Record<string, number> | null;
  totalEstimatedCost: number | null;
}

/**
 * One page of `GET /v1/private/spans`, envelope included.
 *
 * `total` is the assertion, not decoration. The silent failure mode opik#8595
 * guards is a row whose mapping throws being DISCARDED by the driver: the
 * endpoint still answers 200, but with `total` greater than `content.length`.
 * A reader that only collected the rows could not see that at all.
 */
export interface SpanReadPage {
  total: number;
  spans: SpanReadRef[];
}

/**
 * One row of a PROJECT-level traces or spans list read.
 *
 * Separate from `SpanReadRef`, which is the trace-scoped span tree's shape: the
 * fields here are the ones the Logs table sorts and truncates on, and `duration`
 * is the one a sort order is asserted against.
 *
 * `input`/`output`/`metadata` are kept as the server sent them so a caller can
 * measure what `truncate=true` did to each — the whole point of asking for the
 * slim copies is that they are SHORTER, not that they are absent, and `null` and
 * `''` are different answers about a payload the slim path blanked.
 */
export interface LogsRowRef {
  id: string;
  name: string;
  /**
   * Milliseconds, as the list reports it. Nullable because the API's own shape
   * makes it so — a row still being written has no end time and so no duration —
   * and a caller comparing a sort order has to assert it arrived rather than sort
   * a column of nulls and call the result ordered.
   */
  duration: number | null;
  input: unknown;
  output: unknown;
  metadata: unknown;
}

/**
 * One page of a project-level `GET /v1/private/traces` or `GET /v1/private/spans`.
 *
 * `sortableBy` is the gate's only external signal. `ScopeMetadata.canUseDynamicSorting()`
 * decides it from the project's size estimate, and opik#9149 rewrote the query
 * behind that estimate — so an empty `sortable_by` on a small project is the
 * regression, and it is invisible to any read that only collects rows.
 */
export interface LogsReadPage {
  total: number;
  sortableBy: string[];
  rows: LogsRowRef[];
}

/**
 * One trace of a `POST /v1/private/traces/batch` write.
 *
 * `input`/`output` are the JSON sections the compare grid renders per
 * experiment, and the ones the server truncates for display — so a seed that
 * wants an untruncated value asserted has to put it here (or on the dataset
 * item) rather than relying on the trace name.
 */
export interface TraceBatchSeed {
  /** Caller-minted so the seed knows the exact id set it wrote. Must be a UUIDv7. */
  id: string;
  name: string;
  input?: TraceJsonSection;
  output?: TraceJsonSection;
  startTime?: Date;
  endTime?: Date;
  /**
   * The trace's `metadata` payload.
   *
   * Sent only when supplied, and deliberately not defaulted to `{}`: a trace
   * with NO metadata key and one with an empty object are different inputs to
   * a rule's field mapping — the first fails to resolve and the second
   * resolves to an empty value — which is exactly the distinction a spec about
   * an absent mapped field is drawing.
   */
  metadata?: Record<string, unknown>;
  /**
   * Groups this trace into a conversation, as `createTraceWithSource` does.
   *
   * Here because a seed that needs MANY threads needs them in few requests:
   * `trace_threads` rows are materialised from the traces that share a
   * `thread_id`, so seeding tens of threads one trace at a time is tens of
   * round trips and the quickest route to the workspace ingestion rate limit.
   */
  threadId?: string;
  /**
   * The trace's `environment` tag, as `createTraceWithSource` takes it.
   *
   * Sent only when supplied: a trace with no `environment` is the "Untagged"
   * case the Logs environment filter has its own `is_empty` branch for, so an
   * absent value and a present one are different seeds.
   */
  environment?: string;
  /**
   * The trace's `tags`.
   *
   * The trace-side counterpart of `SpanBatchSeed.tags`: a breakdown on `tags`
   * for a TRACE metric groups on `t.tags`, not on the spans' own, so the two
   * have to be seedable independently.
   *
   * Sent only when supplied, and deliberately not defaulted to `[]`: an untagged
   * trace answers `GET /traces/{id}` with the field ABSENT, so "never tagged"
   * and "tagged with nothing" are different rows — and a `tags contains` filter
   * reads them differently. A seed whose whole point is that one trace carries a
   * tag and its batch-mate does not has to be able to write either.
   */
  tags?: string[];
}

/**
 * One page of the spans listing, kept as ids plus the envelope.
 *
 * `total` and `size` are part of the answer, not decoration: a paging spec that
 * only collected ids could not tell "the last page was short" from "the reader
 * stopped early", and the table renders `total` to the user as
 * "Showing 1-25 of 130".
 */
export interface SpanIdPage {
  ids: string[];
  page: number;
  size: number;
  total: number;
}

/**
 * One page of a traces OR spans listing read under a free-text `search`.
 *
 * The same four fields as `SpanIdPage`, under its own name because the two
 * reads it serves are different endpoints and a caller walking the traces
 * listing should not be holding something called a span page. `total` is the
 * load-bearing one here: free-text search's failure mode is rows silently
 * dropped from a result set that still looks like an ordinary list, and a
 * reader that only collected ids could not tell a short page from a short
 * population.
 */
export interface EntityIdPage {
  ids: string[];
  page: number;
  size: number;
  total: number;
}

/**
 * One entry of a `/traces/stats` or `/spans/stats` answer, as the server spells
 * it.
 *
 * Kept as the raw `{ name, type, value }` list rather than reduced to a lookup
 * of the numbers a caller wants, because ABSENCE is a real answer from this
 * endpoint: a stats read that matches no row comes back `{"stats": []}` — not
 * with the counts zeroed — so a helper that answered `0` for a missing
 * `trace_count` would turn "the server reported nothing" into a passing number.
 * The caller asserts the stat is present and then reads it.
 *
 * `value` is `unknown` because the union really is one: a COUNT carries a
 * number, a PERCENTAGE carries a `{ p50, p90, p99 }` object.
 */
export interface ProjectStatRef {
  name: string;
  type: string;
  value: unknown;
}

/** One KPI card as `POST /v1/private/projects/{id}/kpi-cards` answers it. */
export interface KpiCardStat {
  type: 'count' | 'errors' | 'avg_duration' | 'total_cost';
  /**
   * Nullable because the API's own shape is. A caller comparing numbers must
   * assert the value is there rather than default it — `?? 0` would turn "the
   * card returned nothing" into a passing zero.
   */
  currentValue: number | null;
  previousValue: number | null;
}

/**
 * One check inside a `guardrails_validations` entry, as the trace read reports
 * it.
 *
 * `result` is nullable because `GuardrailsValidation.Check` declares it so
 * (only `name` is `@NonNull`): a check that came back without a verdict is a
 * different answer from one that passed, and defaulting it would make the two
 * compare equal.
 */
export interface GuardrailCheckRef {
  name: string;
  result: string | null;
}

/** One `guardrails_validations` entry — a guardrail span and its checks. */
export interface GuardrailValidationRef {
  /** The guardrail's `secondary_id` as written; the API calls it `span_id`. */
  spanId: string;
  checks: GuardrailCheckRef[];
}

/**
 * A trace as `GET /v1/private/traces/{id}` and the project listing report it,
 * reduced to the aggregates that are JOINED onto the trace rather than stored
 * on its row.
 *
 * These nine are one subject, not nine: `TraceDAO.SELECT_BY_IDS` computes all
 * of them in a single query, and opik#9643 (issue-7473) re-grouped and re-joined
 * every one of them on `(id, project_id)` after finding they were keyed on the
 * trace id alone. A trace id is client-minted, so the same id reaching two
 * projects needs no exotic setup — and before the fix each of these fields
 * silently summed, concatenated or deduped across every project that shared it.
 * Reading them one at a time through separate helpers would make a spec issue
 * nine requests to ask one question, and would let a caller assert the cheap
 * half (cost) while leaving the joins nothing watches (guardrails, span scores)
 * exactly as unexamined as they were.
 *
 * Every aggregate is `| null` rather than optional or defaulted, for the reason
 * `TrackedSpanRef` gives: the API OMITS these fields rather than sending an
 * empty value, and "this project's trace carries no comment" is a different
 * answer from "the comments join returned nothing at all". A caller must assert
 * the absence it means rather than let `?? []` turn a missing join into a
 * passing empty list.
 *
 * `feedbackScores` and `spanFeedbackScores` keep only `name` and `value`: the
 * authorship fields have their own reader (`getTraceScoreAuthors`), and
 * `span_feedback_scores` is documented as an AVERAGE per score name over the
 * trace's spans — which is what makes one score name written at two values in
 * two projects a usable discriminator, since a leak surfaces as the mean rather
 * than as an extra row. `comments` is the comment TEXTS, which is what
 * `listTraceComments` returns and what a reader of the panel sees.
 */
export interface TraceAggregates {
  id: string;
  name: string;
  /**
   * The project the read resolved the id to. The whole point of the by-id
   * variant: with one id in several projects, `SELECT_BY_IDS` orders by
   * `(workspace_id, project_id, id) DESC LIMIT 1`, so this names which project's
   * aggregates every other field here should be describing.
   */
  projectId: string;
  totalEstimatedCost: number | null;
  usage: Record<string, number> | null;
  spanCount: number | null;
  llmSpanCount: number | null;
  hasToolSpans: boolean | null;
  providers: string[] | null;
  feedbackScores: Array<{ name: string; value: number }> | null;
  spanFeedbackScores: Array<{ name: string; value: number }> | null;
  comments: string[] | null;
  guardrailsValidations: GuardrailValidationRef[] | null;
}

/**
 * One guardrail row for `POST /v1/private/guardrails`.
 *
 * `secondaryId` is the guardrail SPAN id the API reports back as
 * `guardrails_validations[].span_id`, and it is caller-minted for the same
 * reason trace and span ids are: a spec that wants to assert WHICH project's
 * guardrail came back has to know both ids before it writes either.
 *
 * `config` and `details` are both `@NotNull` on the server, so they are
 * required here rather than defaulted — a seed that omitted them would be
 * refused with a validation error that says nothing about the test.
 */
export interface GuardrailSeed {
  /** The trace (or span) the guardrail validates. */
  entityId: string;
  secondaryId: string;
  name: 'TOPIC' | 'PII' | 'LLM_JUDGE' | 'PROMPT_INJECTION' | 'CUSTOM_CLASSIFIER';
  result: 'passed' | 'failed';
  config: Record<string, unknown>;
  details: Record<string, unknown>;
}

export interface TraceDetail {
  id: string;
  name: string;
  projectId: string;
  feedbackScores: FeedbackScoreRef[];
  /**
   * The trace's `input` payload, untyped and unflattened. Kept as a raw record
   * so a caller can assert on which KEYS the SDK wrote — an absent key and a
   * key set to null are different answers, and any shaped type here would
   * collapse them.
   */
  input: Record<string, unknown> | null;
}

/**
 * The fields of a trace that a partial update must carry through untouched.
 *
 * Deliberately not `TraceDetail`: that shape exists for feedback-score reads
 * and flattens away `output`, `metadata` and `tags`, which are exactly the
 * fields an update that failed to resolve its target row would silently drop.
 *
 * `input`/`output`/`metadata` are `unknown` for the same reason
 * `getTraceSections` keeps them untyped — the caller asserts on what it seeded,
 * and any shaped type here would let a wrongly-shaped read compare equal.
 * `tags` is `string[] | null` because an untagged trace answers with the field
 * absent, which is a different answer from an empty list.
 *
 * `source` is here for the same reason as the rest: it is a stored column an
 * update can silently rewrite, and the one whose value decides which online-
 * evaluation rules sample the trace (`Source.isLoggingSource`). Nullable because
 * the API omits the field rather than reporting a placeholder, and a caller that
 * cares must assert it present rather than default it to the value it is looking
 * for.
 */
export interface TracePayload {
  id: string;
  name: string;
  input: unknown;
  output: unknown;
  metadata: unknown;
  tags: string[] | null;
  source: string | null;
}

/**
 * A trace's stored `metadata` and the thread it was routed to.
 *
 * Separate from `TracePayload`, which asks what an UPDATE preserved and carries
 * no `thread_id` at all. The question here is what an OTLP export's ROOT SPAN
 * handed up to the trace it minted: `OpenTelemetryServiceImpl` copies the root
 * span's whole metadata onto the trace and reads `thread_id` out of that same
 * metadata to route the trace into a thread. So the two fields are written by
 * one mechanism and have to be read together — a resource attribute that leaked
 * into metadata under the key `thread_id` would move every trace of that
 * service into a thread nobody asked for, and the metadata read alone cannot
 * see it.
 *
 * `metadata` is a typed record rather than `unknown` because every caller
 * asserts over its keys; `threadId` is `null`, never defaulted to a string, for
 * the reason the shapes above give — an unthreaded trace and one threaded to
 * the empty string are different answers.
 */
export interface TraceMetadataRef {
  id: string;
  name: string;
  metadata: Record<string, unknown> | null;
  threadId: string | null;
}

/**
 * Whether a trace was CLOSED, and what it says went wrong.
 *
 * Separate from `TracePayload` because the question is different: that shape
 * asks what an update preserved, this one asks whether the writer ever finished
 * the trace at all. A trace submitted without an `end_time` still lists, still
 * opens, and still renders every field it does carry — it simply sits open in
 * the Logs table forever, which is invisible to any assertion about content.
 *
 * Every field is nullable because the API's own shape is, and the difference
 * matters in both directions: an absent `end_time` is the bug, and an absent
 * `error_info` on a trace that threw is a different bug from a present one
 * naming the wrong exception type. A caller must assert them away rather than
 * default them.
 */
export interface TraceLifecycle {
  id: string;
  name: string;
  endTime: string | null;
  errorInfo: { exceptionType: string; message: string | null } | null;
}

/**
 * One span as `GET /v1/private/spans/{id}` answers it.
 *
 * `output` is deliberately untyped, the same reasoning as `getTraceSections`:
 * the only caller asserts on the size of what came back, and a shaped type
 * would force a cast at every read without buying anything.
 */
export interface SpanDetail {
  id: string;
  name: string;
  traceId: string;
  feedbackScores: FeedbackScoreRef[];
  output: unknown;
}

/**
 * A span's whole stored payload — the fields a partial update can silently
 * drop.
 *
 * Deliberately not `SpanDetail`: that shape exists for feedback-score reads and
 * flattens away `input`, `metadata`, `tags`, `type` and `project_id`, which are
 * exactly what an update whose row lookup missed leaves behind. `null`
 * throughout means the server sent nothing, kept distinct from an empty value
 * so a caller can tell "never set" from "wiped".
 */
export interface SpanPayload {
  id: string;
  name: string;
  type: string | null;
  traceId: string | null;
  projectId: string | null;
  input: Record<string, unknown> | null;
  output: Record<string, unknown> | null;
  metadata: Record<string, unknown> | null;
  tags: string[] | null;
  /**
   * The cost the server has stored for this span, or `null` when it stored
   * none.
   *
   * `SpanCostRef` already carries a cost, and this is here anyway because the
   * two reads answer different questions. That one is read off the LISTING, for
   * a spec asserting what server-side pricing resolved; this is the by-id read,
   * for a spec asserting what a sequence of WRITES left in the row — which is
   * the only read that can be taken between two writes, and the only one that
   * can be paired with the version below.
   *
   * `null` rather than 0, for the reason `SpanCostRef` gives: a span the server
   * attributed no cost to and a span billed at zero are different answers, and
   * `SpanJsonRowMapper` maps a stored 0 to an absent cost unless the
   * organization's own price rows set it. A caller that defaulted this to 0
   * could not tell a cleared cost from a free one.
   */
  totalEstimatedCost: number | null;
  /**
   * `total_estimated_cost_version` — the stamp that says the cost above was
   * computed by Opik rather than sent by the client, and from which prices.
   *
   * Read by nothing else in the estate, and it decides real behaviour:
   * `isManualCost` is exactly "a cost with a blank version", so this is what
   * says whether a later update is allowed to recompute the cost. A
   * client-supplied cost mislabelled as Opik-priced is invisible on the page
   * and mis-prices the span on the next write.
   *
   * `null` means the server sent no value, which is how it spells a BLANK
   * version (`StringUtils.defaultIfBlank(..., null)`) — i.e. "this cost is the
   * client's". An empty string is kept as an empty string rather than folded
   * into `null`, so a build that started sending one is visible rather than
   * read as the status quo.
   */
  totalEstimatedCostVersion: string | null;
}

/** One conversation thread as `GET /v1/private/traces/threads/retrieve` answers it. */
export interface ThreadDetail {
  id: string;
  projectId: string;
  /**
   * The thread's own row id, as distinct from `id` (the `thread_id` string the
   * SDK caller chose). The two are not interchangeable: an annotation queue of
   * `scope: 'thread'` takes its items by THIS id, and
   * `POST /annotation-queues/{id}/items/add` accepts the `thread_id` string
   * without error while adding nothing — so a seed that used the wrong one
   * leaves an empty queue rather than a failure. `null` when the endpoint did
   * not answer it, so a caller that needs it asserts rather than passing
   * `'undefined'` on to the queue.
   */
  threadModelId: string | null;
  feedbackScores: FeedbackScoreRef[];
  /**
   * The aggregate `find_thread_by_id` computes over the thread's OWN traces —
   * the half opik#8735 rewrote, and the half `feedbackScores` says nothing
   * about (those come from a join, not from the aggregate).
   *
   * Every field is `| null` rather than optional: an absent aggregate and a
   * zero one are different answers from this endpoint, and a caller that needs
   * one has to assert it is there instead of reading a missing number as 0.
   */
  numberOfMessages: number | null;
  totalEstimatedCost: number | null;
  usage: Record<string, number> | null;
  duration: number | null;
  /** ISO strings, not Dates — compared for byte-identity across reads. */
  startTime: string | null;
  endTime: string | null;
  /** The first/last turn the aggregate selected, as the endpoint serialises them. */
  firstMessage: unknown | null;
  lastMessage: unknown | null;
}

export interface AutomationRuleRef {
  id: string;
  name: string;
  projectIds: string[];
  enabled: boolean;
  /**
   * Fraction in [0, 1] — the backend's own units. The dialog shows a
   * percentage (50), the API stores a fraction (0.5); assertions must use the
   * fraction.
   */
  samplingRate: number;
}

/**
 * A rule read back through the raw REST view rather than the pinned SDK.
 *
 * The SDK bundled with this suite (opik 2.0.40) has no `triggerScope` on any
 * evaluator shape, so `listAutomationRulesForProject` structurally cannot
 * report it. A rule whose whole point is which trace sources it fires on has
 * to be read where the field exists.
 */
export interface AutomationRuleDetail {
  id: string;
  name: string;
  enabled: boolean;
  samplingRate: number;
  /** `production` | `experiment` | `both`. Defaults to `production` server-side. */
  triggerScope: string;
  /**
   * `user_defined_metric_python` | `span_user_defined_metric_python` | … — the
   * discriminator that decides which entity the rule scores and, with it, which
   * Redis stream carries its messages. A spec about span-scope behaviour that
   * silently got a trace-scope rule would be exercising the wrong stream, so
   * this is read back rather than assumed from the create payload.
   */
  type: string;
  /**
   * The rule's filters, exactly as the GET answers them — not narrowed to
   * `BackendFilter`.
   *
   * A mapped type here would quietly normalise the read: the server strips the
   * frontend's transient `id` and adds `key: ""` where the field was absent, and
   * a spec asserting that an unedited save preserved a filter has to be able to
   * see both of those as themselves rather than as an object that happens to
   * mapped-compare equal. `null` means the field came back absent, which is a
   * different answer from `[]` — an unfiltered rule and a rule whose filters
   * were cleared are exactly what such a spec is telling apart.
   */
  filters: Array<Record<string, unknown>> | null;
}

/** Fields every user-defined-metric-python rule carries, whatever it scores. */
interface PythonRuleCommon {
  projectId: string;
  name: string;
  /** Fraction in [0, 1], the backend's own units — not the dialog's percentage. */
  samplingRate: number;
  /** Python source for the metric class. */
  metric: string;
  triggerScope?: 'production' | 'experiment' | 'both';
  enabled?: boolean;
  /**
   * Rule filters, in the same wire shape the REST layer uses everywhere else.
   *
   * Seedable here because the edit dialog cannot always set them: for
   * `trigger_scope=experiment` the whole filtering-and-sampling section is not
   * rendered at all, so a spec about what an unedited save does to a filtered
   * experiment rule has no UI path to create one.
   */
  filters?: BackendFilter[];
}

/**
 * Arguments for `createAutomationRule`, split by what the rule scores — because
 * the scopes do not take the same `code`.
 *
 * Trace and span rules map named `score()` parameters onto extraction paths, so
 * `arguments` is mandatory: the backend refuses to call the evaluator with an
 * empty argument map. A thread rule has no argument map at all — the engine
 * hands the metric the whole conversation as `score()`'s first positional
 * argument — so `arguments` is not merely optional there, it is meaningless, and
 * a union says that where an optional field would only imply it.
 */
export type CreatePythonRuleArgs =
  | (PythonRuleCommon & {
      /**
       * Which entity the rule scores. Defaults to the trace-scope evaluator.
       * `span_user_defined_metric_python` is the same metric contract applied to
       * spans — and, because scope decides the Redis stream, the only way to
       * assert on span-scope online scoring at all.
       */
      type?: 'user_defined_metric_python' | 'span_user_defined_metric_python';
      /** `score()` parameter name -> extraction path (e.g. `output.answer`). */
      arguments: Record<string, string>;
    })
  | (PythonRuleCommon & {
      /**
       * Thread scope: scored once per thread when the thread is CLOSED, off its
       * own Redis stream. Nothing scores while a thread is still open, so a spec
       * using this must close the thread itself rather than wait.
       */
      type: 'trace_thread_user_defined_metric_python';
      arguments?: never;
    });

/**
 * The score types an `llm_as_judge` output schema entry may declare, as
 * `LlmAsJudgeOutputSchemaType` enumerates them. A union rather than `string`
 * so a typo is a compile error here, instead of a 400 from the API mid-seed
 * with nothing naming which entry was wrong.
 */
export type JudgeOutputSchemaType = 'BOOLEAN' | 'INTEGER' | 'DOUBLE';

/**
 * The `code.model` block of an `llm_as_judge` rule, exactly as REST stores it.
 *
 * `customParameters` is the free-form slot the provider config is carried in
 * (`thinking`, and anything else a caller persisted alongside it). `null` is
 * the API's own answer for "nothing set" and is kept distinct from `{}` here
 * on purpose: a serializer that collapses one into the other is precisely what
 * this shape is read back to catch.
 */
export interface LlmJudgeModelRef {
  name: string;
  temperature: number | null;
  customParameters: Record<string, unknown> | null;
}

/**
 * The provider API a judge rule asks its model for, as `LlmAsJudgeModelApi`
 * enumerates it — one value today, plus genuinely absent.
 *
 * A union with `undefined` rather than a plain string because absence is a
 * state the product distinguishes: a decisions-ONLY model (Jev) resolves to the
 * Decisions API with no `api` key at all, while a model its provider also
 * serves over chat (gpt-6-luna) reaches it only when the rule says so. So a
 * read that defaulted the absent case to `'decisions'` would make
 * "the key round-tripped" true for a rule that never carried it.
 */
export type JudgeModelApi = 'decisions';

/**
 * The `code` of one judge rule as a caller wants to WRITE it, with every field
 * the decision-model validator reads left expressible — including the shapes it
 * exists to refuse.
 *
 * Deliberately un-defaulted and deliberately flat, unlike `createLlmJudgeRule`
 * above, which fills in a model, a schema and a variable map so a seed can be
 * one line. `DecisionModelRuleValidator`'s whole contract is which payloads are
 * rejected, and every default is a field a rejection test cannot then state: a
 * builder that always sent exactly one USER message cannot express the
 * two-message refusal, and one that always sent a BOOLEAN schema cannot express
 * the INTEGER one. `maxCostUsd` is omitted from the request when absent rather
 * than sent as `null` for the same reason it is on `createLlmJudgeRule` — the
 * validator refuses a budget that is PRESENT, so "no budget" and "a null
 * budget" have to stay distinguishable.
 */
export interface JudgeRuleWrite {
  /**
   * The evaluator discriminator. `trace_thread_llm_as_judge` is in the union
   * because "a thread rule cannot use a decisions model" is one of the
   * refusals, and it is unreachable from the two trace/span types.
   */
  type: 'llm_as_judge' | 'span_llm_as_judge' | 'trace_thread_llm_as_judge';
  projectId: string;
  name: string;
  model: { name: string; temperature?: number; api?: JudgeModelApi };
  messages: Array<{ role: string; content: string }>;
  /**
   * Absent for a thread rule, which takes none — the scorer hands the metric
   * the rendered conversation rather than binding fields of one entity.
   */
  variables?: Record<string, string>;
  schema: Array<{ name: string; type: JudgeOutputSchemaType; description: string }>;
  maxCostUsd?: number;
  samplingRate?: number;
  /**
   * Defaults to FALSE here, the opposite of `createLlmJudgeRule`.
   *
   * A validation spec creates rules it never wants to fire: an enabled judge
   * rule on a shared workspace starts sampling real traffic the moment it is
   * stored, and every call it makes is billed. The rules this writes exist to
   * be accepted or refused, never to score.
   */
  enabled?: boolean;
}

/**
 * One `llm_as_judge` rule's whole stored body — the top-level fields the editor
 * can change, plus `code` exactly as `GET /automations/evaluators/{id}` answers
 * it.
 *
 * A sibling of the narrow readers above rather than a replacement for them: a
 * caller asking "did the model block survive" wants `getLlmJudgeModel`'s
 * validated shape, while a caller comparing two rules wants everything, and
 * wants it un-normalised. `code` is therefore a bare record and is NOT mapped
 * into camelCase: the clone spec's question is whether the frontend rebuilt the
 * body faithfully, and any normalisation here would hide a difference in a key
 * this suite does not happen to model (`seed`, `custom_parameters`, a score
 * entry's `unsaved` flag). Absent keys stay absent for the same reason —
 * `max_cost_usd` is dropped from the response entirely once cleared, which is a
 * different answer from the explicit `null` the form sends.
 */
export interface LlmJudgeRuleBodyRef {
  id: string;
  name: string;
  enabled: boolean;
  /** Fraction in [0, 1] — the backend's own units, not the panel's percentage. */
  samplingRate: number;
  /** `production` | `experiment` | `both`. */
  triggerScope: string;
  code: Record<string, unknown>;
}

/** One line of a rule's user-facing log stream. */
export interface AutomationRuleLogRef {
  level: string;
  message: string;
  /**
   * The line's `trace_id` marker — what the `/automation-logs` table renders in
   * its marker column and what `GET .../logs?trace_id=` filters on.
   *
   * `null`, not defaulted to the empty string, because absence is a real answer
   * the endpoint gives: a thread-scope rule's lines carry `thread_model_id`
   * instead (`UserLog.THREAD_MODEL_ID`), so a caller partitioning a stream by
   * trace has to be able to tell "this line is about no trace" from "this line
   * is about a trace whose id is blank".
   */
  traceId: string | null;
}

/**
 * Why one rule has not scored a trace, as
 * `GET /v1/private/automations/evaluators/traces/{trace_id}/scoring-statuses`
 * reports it (`OnlineScoringStatus`, opik#9386).
 *
 * Every field is required. The wire shape makes them all optional, but each one
 * carries a meaning that a default would silently forge: a missing `state`
 * defaulted to `failed` is an answer the endpoint never gave, and `attempt`
 * defaulted to 0 is the value the product uses for "not retrying" — so a read
 * that lost the field would present as a settled status. `readScoringStatus`
 * throws instead, which is a fact about the response rather than something for
 * a spec to code around.
 */
export interface OnlineScoringStatusRef {
  ruleId: string;
  /** Set for a test suite's assertion judge, whose rule id is not stable. */
  suiteAssertion: boolean;
  state: 'retrying' | 'failed' | 'skipped';
  /** `OnlineScoringStatus.Reason` — `unresolved_arguments`, `not_configured`, … */
  reason: string;
  /** The failed delivery while retrying; 0 otherwise. */
  attempt: number;
  /** Deliveries before giving up while retrying; 0 otherwise. */
  maxAttempts: number;
}

/**
 * One content part of a structured (multimodal) judge message.
 *
 * Only the fields the specs assert on are modelled; `video_url` / `audio_url`
 * exist on the wire too and are left off deliberately rather than typed and
 * ignored.
 */
export interface JudgeMessageContentPartRef {
  type: string;
  text: string | null;
  imageUrl: { url: string; detail: string | null } | null;
}

/**
 * One judge message exactly as `GET /automations/evaluators/{id}` returns it.
 *
 * `content` and `contentArray` are the API's own two mutually-exclusive shapes
 * (`LlmAsJudgeMessage`), and telling them apart is the whole point of the specs
 * that use this: prose must come back as `content`, a genuine multimodal array
 * must come back as `contentArray`. They are therefore kept as the nullable
 * union the server sends rather than collapsed into one "text" field, which
 * would erase the distinction under test.
 */
export interface JudgeMessageRef {
  role: string;
  content: string | null;
  contentArray: JudgeMessageContentPartRef[] | null;
}

/** One content part as the create endpoint accepts it — wire keys, not the read shape. */
export interface JudgeMessageContentPartWrite {
  type: string;
  text?: string;
  image_url?: { url: string; detail?: string };
}

/**
 * One judge message as the create endpoint accepts it.
 *
 * A union rather than one interface with two optional fields, so "exactly one
 * of `content` / `contentArray`" is a compiler guarantee instead of a comment:
 * `LlmAsJudgeMessage` accepts one shape or the other, and a message carrying
 * both — or neither — is a 4xx the caller only discovers at run time. The
 * `?: never` arms keep both keys readable on the union, which is what lets
 * `createLlmJudgeRule` serialize them without narrowing first.
 */
export type JudgeMessageWrite =
  | { role: 'SYSTEM' | 'USER'; content: string; contentArray?: never }
  | {
      role: 'SYSTEM' | 'USER';
      content?: never;
      contentArray: JudgeMessageContentPartWrite[];
    };

/**
 * One page of `GET /automations/evaluators/`, status included rather than thrown.
 *
 * The listing answering 200 at all is the assertion in
 * `online-evaluation-json-looking-judge-prompts.spec.ts` — the regression it
 * guards turned the whole page into a 500 — so the status has to be a value the
 * spec can compare, not an exception the client raises on its way out.
 */
export interface AutomationRuleEvaluatorPageRef {
  status: number;
  /** Server-reported total for the query, not the length of this page. */
  total: number;
  names: string[];
  /**
   * The server's own reason on a non-2xx, `null` on success.
   *
   * Carried because the failure this type exists to describe is a 500, and
   * `expect(listing.status).toBe(200)` alone reports "expected 200, received
   * 500" — true, and useless. The stack trace naming the unreadable rule is in
   * the response body, so a spec that fails at 3am should print it.
   */
  message: string | null;
}

/**
 * A trace `input`/`output`/`metadata` payload as the REST API accepts it.
 *
 * The endpoint stores a bare `JsonNode`, so a scalar, an array and an object
 * are all legal — and the online-scoring variable extraction behaves
 * differently for each, which is the point of
 * `online-evaluation-non-object-sections.spec.ts`. The pinned SDK's
 * `JsonListStringWrite` narrows this to object / array-of-objects / string, so
 * the number and scalar-array cases have to be widened here and cast at the
 * call, the same way `rawFetch` exists for calls the pinned SDK can't express.
 */
export type TraceJsonSection = Record<string, unknown> | unknown[] | string | number;

/**
 * One row of `GET /v1/private/environments` — a name the workspace knows.
 *
 * Only the id and the name: the id is what the delete endpoint takes, and the
 * name is what a trace carries and what the dropdown and the `environment`
 * query param are keyed on. The colour and position are presentation.
 */
export interface EnvironmentRef {
  id: string;
  name: string;
}

export interface AnnotationQueueReviewerRef {
  username: string;
  itemsScored: number;
}

export interface AnnotationQueueDetail {
  id: string;
  name: string;
  itemsCount: number;
  reviewers: AnnotationQueueReviewerRef[];
}

/** One threshold on a named feedback score, inside an automation condition group. */
export interface QueueScoreConditionRef {
  scoreName: string;
  /**
   * The wire operator, narrowed to what `ScoreConditionOperator` deserializes.
   * Anything else is refused by the backend as it reads the payload, so a spec
   * that sent one would fail on a Jackson message rather than on the claim it
   * was making — and the read side below has to widen back out of `string`
   * anyway, so the union is what both ends agree on.
   */
  operator: '<' | '>' | '=';
  value: number;
}

/**
 * A queue's automation block as the API returns it.
 *
 * `groups` is the disjunction of conjunctions flattened to arrays, so a spec can
 * compare the whole structure with `toEqual` rather than reaching into it — a
 * lookup of "my group" would pass just as well against a payload that also
 * carried groups nobody configured.
 *
 * `maxItemsInQueue` is `null` only when the key is genuinely absent from the
 * response; it is never defaulted to a number, because the value a defaulting
 * read would invent is exactly the one a round-trip assertion expects.
 */
export interface QueueAutomationRef {
  enabled: boolean;
  maxItemsInQueue: number | null;
  groups: QueueScoreConditionRef[][];
}

/**
 * One automation filter, as the API stores and returns it — the shape opik#9831
 * replaced score conditions with, which can read anything the Logs trace and
 * thread filters read rather than feedback scores alone.
 *
 * A sibling of {@link QueueScoreConditionRef} rather than a widening of it: that
 * shape is the score condition the dialog's feedback-score block writes, with a
 * numeric `value` and a three-operator union, and every existing caller compares
 * whole groups of it with `toEqual`. This one is the wire record — `value` is
 * the string the API round-trips (`'4'`, not `4`), `operator` is any of the Logs
 * filter operators, and `key` is present only for the keyed fields
 * (`feedback_scores`, `metadata`, `usage`). Keeping them apart means a spec
 * asserting a `tags contains` round-trip cannot be satisfied by a read that
 * coerced the value to a number, which is precisely the kind of silent rewrite
 * the round-trip exists to catch.
 *
 * `key` is OMITTED rather than null when the field carries none: the API leaves
 * the key out of its response for an unkeyed filter, and a `toEqual` over the
 * whole group is the assertion these specs make.
 */
export interface QueueAutomationFilterRef {
  field: string;
  operator: string;
  key?: string;
  value: string;
}

/**
 * A queue's automation block read WITHOUT narrowing its filters to feedback
 * scores — the counterpart of {@link QueueAutomationRef} for the non-score
 * filters opik#9831 added.
 *
 * `filterGroups` is the whole OR-of-ANDs structure, so a spec compares it with
 * `toEqual` instead of reaching into it: finding "my group" inside the response
 * would pass just as well against an automation that also carried groups nobody
 * configured, which is the half a disable-save regression breaks.
 */
export interface QueueFilterAutomationRef {
  enabled: boolean;
  maxItemsInQueue: number | null;
  filterGroups: QueueAutomationFilterRef[][];
}

/** One row of `POST /v1/private/annotation-queues/{id}/items/search`. */
export interface AnnotationQueueItemRef {
  id: string;
  /**
   * How the item reached the queue — `manual` or `automated`. Nullable so an
   * omitted `source` fails the caller's own assertion rather than being
   * silently replaced with the value that assertion is looking for.
   */
  source: string | null;
}

/** One trigger config of an alert, with the value the threshold validation is about. */
export interface AlertTriggerConfigRef {
  /** e.g. `threshold:cost`. */
  type: string;
  configValue: Record<string, string>;
  /**
   * Which OR-group this config belongs to, for the condition builder opik#8481
   * moved into `pages-shared`. Same index = AND, different index = OR, and the
   * editor re-buckets the flat config list by it when it reopens an alert — so
   * the index IS the group structure.
   *
   * ABSENT, not 0, when the server stored no group — every `threshold:cost`,
   * `threshold:latency` and `threshold:errors` config, and the pre-grouping
   * "implicit OR" shape. Defaulting it to 0 would present an ungrouped config
   * as AND-ed with whatever else landed in group 0. Optional rather than
   * `| null` so that callers comparing a whole config map with `toEqual` — the
   * shape `alert-threshold-config-validation.spec.ts` deliberately asserts on —
   * are unaffected by a key that has nothing to say about their triggers.
   */
  groupIndex?: number;
}

/** One trigger of an alert, with its configs. */
export interface AlertTriggerRef {
  /** e.g. `trace:cost`. */
  eventType: string;
  triggerConfigs: AlertTriggerConfigRef[];
}

/** An alert read back by id, down to the trigger configs. */
export interface AlertDetail {
  id: string;
  name: string;
  enabled: boolean;
  triggers: AlertTriggerRef[];
}

/**
 * The write shape of an alert carrying threshold triggers.
 *
 * `configValue` is a free-form string map on purpose: the payloads this exists
 * to send are deliberately malformed (a missing key, a non-numeric window), and
 * no typed config shape can express those.
 *
 * `id` is caller-supplied because `POST /v1/private/alerts` answers 201 with no
 * body, and because `PUT /v1/private/alerts/{id}` re-mints the row's id from the
 * body rather than from the path — an update that omits it leaves the caller's
 * id dangling, so every write here sends it.
 */
export interface AlertWrite {
  id: string;
  name: string;
  projectId: string;
  webhookUrl: string;
  enabled?: boolean;
  triggers: Array<{
    eventType: string;
    triggerConfigs: Array<{ type: string; configValue: Record<string, string> }>;
  }>;
}

/** The write shape of an annotation queue, including its automation block. */
export interface AnnotationQueueWrite {
  id: string;
  projectId: string;
  name: string;
  scope: 'trace' | 'thread';
  /**
   * The annotator-facing instructions the create/edit sheet's Instructions
   * field writes. Omitted from the request entirely when not given rather than
   * sent as `''`: the server drops the key from the read-back of a queue
   * carrying none, so "never set" and "set to blank" are distinguishable
   * states and a seed must be able to produce either.
   */
  instructions?: string;
  /**
   * How many distinct annotators an item needs before the reviewer flow calls
   * it Completed — the create sheet's "Annotators per item", and the ceiling
   * `getItemState` compares the distinct-annotator count against.
   *
   * Omitted from the request entirely when not given rather than sent as `1`:
   * the field is `@Nullable` on the API and absent is what every queue written
   * before it existed carries, so a seed has to be able to produce that state
   * as well as an explicit number.
   */
  annotatorsPerItem?: number;
  feedbackDefinitionNames?: string[];
  automation?: {
    enabled: boolean;
    maxItemsInQueue?: number;
    groups?: QueueScoreConditionRef[][];
    /**
     * Automation filter groups written verbatim — the general form of `groups`,
     * for the non-score fields opik#9831 opened automation up to.
     *
     * Alongside `groups` rather than replacing it so the specs that write score
     * conditions keep saying what they mean (a named score and a threshold)
     * while a spec about `tags contains` can say that. Supplying both is a
     * caller error and throws: the two would have to be merged into one
     * `filter_groups`, and the order a merge chose would silently decide what
     * a round-trip assertion compares against.
     */
    filterGroups?: QueueAutomationFilterRef[][];
  };
}

/**
 * One row of `GET /v1/private/traces/threads` — the aggregate the Threads view
 * renders per conversation. Every field a wrong `traces` prefilter would corrupt
 * is carried through, because the aggregates are the part no page shows as an
 * error: a thread with the right id but a wrong message count or cost still
 * renders as a perfectly ordinary row.
 */
/**
 * The `groups` array the Experiments page sends by default — `DEFAULT_GROUPS`
 * in `useExperimentsGroupsAndFilters.ts`, verbatim.
 *
 * Exported because a spec about the DEFAULT grouping must not restate it:
 * `field: 'dataset_id'` is the column the page groups by out of the box
 * (opik#9374, OPIK-8654), and the label the UI renders over that column is
 * "Item source" rather than "Dataset" — so a spec that reasoned from the
 * rendered label and sent `field: 'item_source'` would get a 400 from
 * `GroupingFactory`. `id: 'default_groups'` is part of the value the page
 * stores, not a nonce.
 */
export const DEFAULT_EXPERIMENT_GROUPS = JSON.stringify([
  { id: 'default_groups', field: 'dataset_id', type: 'string', direction: 'ASC', key: '' },
]);

/**
 * One group's row in `GET /v1/private/experiments/groups/aggregations`.
 *
 * Every aggregate is `number | undefined` and never defaulted. The endpoint
 * OMITS an aggregate it has nothing to report — a group whose experiments carry
 * no priced span has no `total_estimated_cost_avg` at all — and that absence is
 * what the UI renders as a blank cell rather than as a dash. A `?? 0` here
 * would turn "this group has no cost to report" into "this group cost nothing",
 * which are the two answers a reader of the table most needs told apart.
 */
export interface ExperimentGroupAggregationsEntry {
  /** The group value's display name — the dataset's name, for the default grouping. */
  label: string | null;
  experimentCount?: number;
  traceCount?: number;
  totalEstimatedCost?: number;
  totalEstimatedCostAvg?: number;
  durationP50?: number;
  durationP90?: number;
  durationP99?: number;
  /**
   * `feedback_scores`, flattened to name -> average, or `undefined` when the
   * payload carried no array at all.
   *
   * A separate shape from the numeric aggregates above because the wire form is
   * a `List<FeedbackScoreAverage>` rather than a scalar, and because the group
   * row renders every entry of it: `FeedbackScoreListCell.Aggregation` reads
   * `feedback_scores` out of `meta.aggregationMap` and joins
   * `"<name> (avg): <value>"` over the whole list, so a spec that compared one
   * name would pass against a cell that also named two it should not have.
   *
   * `undefined` is kept distinct from `{}` for the same reason the cost fields
   * are optional: a group that reports no scores at all and one that reports an
   * empty list are different answers from the server, even though the UI
   * renders both as an empty cell.
   */
  feedbackScores?: Record<string, number>;
}

/** One group in `GET /v1/private/experiments/groups`, and what it answered. */
export interface ExperimentGroupsResponse {
  /** The HTTP status, verbatim — this endpoint is permission-gated (opik#9492). */
  status: number;
  message: string;
  /**
   * Group value -> its label, for the top level of the grouping. `null` when
   * the response carried no `content` object.
   */
  groups: Record<string, string | null> | null;
}

export interface ThreadRowRef {
  id: string;
  numberOfMessages: number | null;
  totalEstimatedCost: number | null;
  usage: Record<string, number> | null;
  duration: number | null;
  /** ISO strings, not Dates — these are compared for byte-identity across reads. */
  startTime: string | null;
  endTime: string | null;
  status: string | null;
  /**
   * The first and last turn the row's aggregate selected, as the endpoint
   * serialises them — the two columns the Threads table renders as "First
   * message" and "Last message".
   *
   * Carried here for the same reason the numbers above are: they are chosen by
   * the aggregate over the thread's traces, so a read that aggregated the wrong
   * SUBSET of a conversation answers a different pair while the row still looks
   * entirely ordinary. `unknown` rather than `string`: the column is a
   * `JsonListString`, so a turn whose input was an object comes back as one.
   */
  firstMessage: unknown | null;
  lastMessage: unknown | null;
}

/** Percentile bucket a `PERCENTAGE` stat item carries instead of a scalar. */
export interface StatPercentiles {
  p50?: number;
  p90?: number;
  p99?: number;
}

/**
 * One value from the threads-stats endpoint. `COUNT` and `AVG` items are
 * scalar; a `PERCENTAGE` item (today, `duration`) is a percentile object. Kept
 * as a union so a caller cannot read a percentile object as though it were a
 * number.
 */
export type ThreadStatValue = number | StatPercentiles | null;

/**
 * Narrow a stat to a number, or throw naming the stat. Use this instead of
 * casting: the percentile case is a real shape from this endpoint, not a
 * type-system inconvenience. Throws rather than asserting so this module stays
 * free of test-runner imports.
 *
 * Accepts `undefined` so a *missing* stat fails here, loudly and named, rather
 * than being silently tested into an `if` at the callsite — an absent aggregate
 * is a regression, not a reason to skip a comparison.
 */
export function numericStat(value: ThreadStatValue | undefined, name: string): number {
  if (value === undefined) {
    throw new Error(`stat "${name}" is absent from the stats response`);
  }
  if (typeof value !== 'number') {
    throw new Error(
      `stat "${name}" is not scalar (got ${JSON.stringify(value)}) — ` +
        'a percentile object here means the endpoint changed shape',
    );
  }
  return value;
}

/**
 * One item of the project home page's "Recent activity" list.
 *
 * `type` and `name` are plain strings rather than a narrowed union: the list is
 * an open set the backend adds to (seven `ActivityType`s today), and a spec
 * about one of them wants an unknown new type to arrive and be counted, not to
 * fail type-checking or be silently dropped.
 */
export interface RecentActivityItemRef {
  /** `trace_daily`, `experiment`, `dataset_version`, … */
  type: string;
  /** The rendered right-hand value. For `trace_daily` this is the COUNT. */
  name: string;
  id: string;
  createdAt: string;
}

/** The `GET /projects/{id}/activities` envelope, `total` included. */
export interface RecentActivityPageRef {
  total: number;
  items: RecentActivityItemRef[];
}

/** A backend filter as the REST layer serialises it (the `filters` query param). */
export interface BackendFilter {
  field: string;
  operator: string;
  value: string;
  type?: string;
  key?: string;
}

/** Optional rolling window applied to a windowed read (`from_time`/`to_time`). */
export interface ReadWindow {
  fromTime?: Date;
  toTime?: Date;
}

export interface OptimizationRef {
  id: string;
  name: string;
  status: OptimizationStatus;
  objectiveName: string | null;
  datasetName: string | null;
  numTrials: number;
  /**
   * Baseline/best objective scores. NOTE: a healthy run can legitimately score
   * 0 (a weak model won't emit exact-match labels), so tests assert these are
   * present and in [0,1] — never that the run "improved".
   */
  baselineObjectiveScore: number | null;
  bestObjectiveScore: number | null;
  /**
   * The run's whole one-time spend, as the "Optimization cost" column renders
   * it — the sum of its trials' experiment costs plus the optimizer-internal
   * traces attributed to it by tag.
   *
   * `number | null` rather than `?? 0`, and for the same reason as
   * `SpanCostRef.totalEstimatedCost`: an aggregate that never ran and a run
   * that really cost nothing are different answers, and collapsing them lets a
   * spec assert a cost against an aggregate that was simply absent.
   */
  totalOptimizationCost: number | null;
}

/**
 * One page of the optimization runs list, envelope included.
 *
 * `total` is what says the page is a page OF something: a spec asserting that
 * every run's aggregates survive being paged has to know the whole population
 * was reached, and a short page whose `total` disagreed with the rows is itself
 * the finding.
 */
export interface OptimizationPageRef {
  total: number | null;
  content: OptimizationRef[];
}

/**
 * One assertion verdict against one trace, as `PUT /v1/private/assertion-results`
 * takes it — the rows a test-suite run's judge would have written.
 *
 * This is the only route to a chosen pass rate. A real `opik.run_tests` run
 * decides pass/fail with an LLM judge, which cannot be steered to a ratio, so
 * any spec about what a pass-rate CELL renders has to write the verdicts
 * directly. `ExperimentDAO`'s `pass_rate_agg` then computes off these rows
 * exactly as it would for a judged run: an item passes when every assertion on
 * its trace passed, and an experiment's `pass_rate` is its passing items over
 * its items carrying assertions at all.
 *
 * `name` must be non-empty: the query counts an item as having assertions via
 * `countIf(ar.name != '')`, so a blank name writes a row the pass rate cannot
 * see.
 */
export interface AssertionResultSeed {
  /** The trace the verdict is attached to — an experiment item's `trace_id`. */
  traceId: string;
  /** The assertion's name. Must be non-empty; see above. */
  name: string;
  status: 'passed' | 'failed';
}

/**
 * One group of `GET /v1/private/experiments/groups/aggregations`, keyed in the
 * answer by the grouped field's value (the item source's dataset id, under the
 * Experiments page's default grouping).
 *
 * `aggregations` is kept as the server sent it rather than mapped onto named
 * fields, because ABSENCE is part of the contract: the endpoint omits
 * `pass_rate_avg` / `passed_count_sum` / `total_count_sum` entirely for a group
 * holding no evaluation-suite experiment, and opik#9646 was a frontend reading
 * three keys (`pass_rate`, `passed_count`, `total_count`) this endpoint has
 * never answered. A mapped shape would turn "the key is not there" into
 * `undefined` and lose the distinction a rename assertion needs.
 */
export interface ExperimentGroupAggregationRef {
  /** The group's own label — the item source's name. Null when unlabelled. */
  label: string | null;
  /** The group's aggregation map, verbatim. */
  aggregations: Record<string, unknown>;
}

/**
 * One grouping level for the experiment group reads, as `GroupingFactory`
 * parses it off the `groups` query param.
 *
 * `key` is the sub-path a dictionary grouping (Configuration) addresses and is
 * the empty string for the scalar fields; it is required rather than optional
 * so a caller cannot omit it and silently get a grouping the page would not
 * produce.
 */
export interface ExperimentGroupBy {
  field: string;
  key: string;
  type: 'string' | 'number' | 'list' | 'dictionary';
}

/**
 * Grouping by item source — the one the Experiments page and the prompt detail
 * page's Experiments tab both land on when the URL carries no `groups` param
 * (`DEFAULT_GROUPS`, OPIK-8654).
 */
export const GROUP_BY_ITEM_SOURCE: ExperimentGroupBy = {
  field: 'dataset_id',
  key: '',
  type: 'string',
};

/** Backend discriminator for Dataset vs Test Suite (shared DB table). */
const TEST_SUITE_TYPE = 'evaluation_suite';

/**
 * The marker key a rule log line carries its trace under — `UserLog.TRACE_ID`,
 * and the same key `GET .../logs?trace_id=` builds its `markers[]` predicate on.
 *
 * Named rather than inlined because the `/automation-logs` table addresses the
 * same column as `marker_trace_id` (see `AutomationLogsPage.readRows`), so the
 * API side and the rendered side are reading one contract from two directions.
 */
const AUTOMATION_LOG_TRACE_MARKER = 'trace_id';

/**
 * Map one dataset row — from the list or from a detail read, which answer the
 * same shape — onto `DatasetSummaryRef`.
 *
 * Every count is required. `?? 0` is deliberately absent: the empty-dataset
 * case is asserted to report zeros, so defaulting a missing count to 0 would
 * make that assertion pass on a response that carried no count at all.
 */
function toDatasetSummary(row: unknown): DatasetSummaryRef {
  const d = row as {
    id?: string;
    name?: string;
    dataset_items_count?: number;
    experiment_count?: number;
    optimization_count?: number;
    most_recent_experiment_at?: string | null;
    last_created_experiment_at?: string | null;
    most_recent_optimization_at?: string | null;
    latest_version?: { version_hash?: string; version_name?: string } | null;
  };
  const requireCount = (value: number | undefined, field: string): number => {
    if (typeof value !== 'number' || Number.isNaN(value)) {
      throw new Error(
        `toDatasetSummary: dataset '${d.name ?? d.id}' returned no numeric ${field}`,
      );
    }
    return value;
  };
  if (typeof d.id !== 'string' || typeof d.name !== 'string') {
    throw new Error('toDatasetSummary: dataset row carried no id/name');
  }
  return {
    id: d.id,
    name: d.name,
    datasetItemsCount: requireCount(d.dataset_items_count, 'dataset_items_count'),
    experimentCount: requireCount(d.experiment_count, 'experiment_count'),
    optimizationCount: requireCount(d.optimization_count, 'optimization_count'),
    latestVersionHash: d.latest_version?.version_hash ?? null,
    latestVersionName: d.latest_version?.version_name ?? null,
    mostRecentExperimentAt: d.most_recent_experiment_at ?? null,
    lastCreatedExperimentAt: d.last_created_experiment_at ?? null,
    mostRecentOptimizationAt: d.most_recent_optimization_at ?? null,
  };
}

/** The evaluator shape a version or an item carries, as far as the suite surfaces read it. */
type RawEvaluator = {
  type?: string;
  config?: { schema?: Array<{ name?: string }> };
};

/**
 * The assertion names a list of evaluators resolves to, computed the way the
 * FE's `extractAssertions` computes it: the FIRST evaluator only, and only when
 * it is an `llm_judge`.
 *
 * Deliberately not "every assertion on every evaluator". The sheet's meta block
 * and its per-item Assertions section both go through `extractAssertions`, so a
 * spec comparing the API against the screen has to apply the same rule — a
 * helper that flattened all of them would disagree with the UI on exactly the
 * suite that has two evaluators, and report that disagreement as a product bug.
 */
/**
 * A `List<FeedbackScoreAverage>` from the wire, flattened to name -> average.
 *
 * `undefined` when the field was absent rather than an array: the backend omits
 * an aggregate it has nothing to report, and "this group reports no scores" is a
 * different answer from "this group reports an empty list of them". Collapsing
 * the two to `{}` is the `?? 0` mistake in map form.
 *
 * Throws on a nameless entry or a non-finite value rather than dropping it. A
 * dropped entry would make a downstream comparison against the rendered cell
 * pass for having compared fewer scores than the page is showing, which is the
 * one failure a spec reading this is here to catch.
 */
function toScoreAverages(raw: unknown, context: string): Record<string, number> | undefined {
  if (!Array.isArray(raw)) return undefined;
  const out: Record<string, number> = {};
  for (const node of raw) {
    const entry = (node ?? {}) as { name?: unknown; value?: unknown };
    if (typeof entry.name !== 'string' || entry.name === '') {
      throw new Error(`${context} carried a nameless feedback score: ${JSON.stringify(node)}`);
    }
    const value = Number(entry.value);
    if (!Number.isFinite(value)) {
      throw new Error(
        `${context} score '${entry.name}' is not a finite number ` +
          `(got ${JSON.stringify(entry.value)})`,
      );
    }
    out[entry.name] = value;
  }
  return out;
}

function toAssertionNames(evaluators: unknown): string[] {
  const first = (Array.isArray(evaluators) ? evaluators : [])[0] as RawEvaluator | undefined;
  if (!first || first.type !== 'llm_judge') return [];
  return (first.config?.schema ?? []).map((entry) => String(entry.name ?? ''));
}

/**
 * Assertion names back into the `llm_judge` evaluator the backend stores and
 * `extractAssertions` reads — the inverse of `toAssertionNames`.
 *
 * The `messages` are required by the shared LlmAsJudgeCode schema and are
 * replaced by the backend's own copy, so their content is irrelevant here; only
 * `schema[].name` is ever read back. Kept minimal on purpose rather than
 * copying the FE's full default prompt, which would go stale silently.
 */
function packLlmJudge(assertionNames: string[]): unknown[] {
  return [
    {
      name: 'llm_judge',
      type: 'llm_judge',
      config: {
        version: '1',
        name: 'llm_judge',
        model: { name: null, temperature: null, seed: null, customParameters: null },
        messages: [
          { role: 'SYSTEM', content: 'replaced by the backend' },
          { role: 'USER', content: 'replaced by the backend' },
        ],
        variables: { input: 'input', output: 'output' },
        schema: assertionNames.map((name) => ({
          name,
          type: 'BOOLEAN',
          description: name,
        })),
      },
    },
  ];
}

/**
 * `{pass_threshold, runs_per_item}` onto `ExecutionPolicyRef`, keeping absence
 * absent. A version or item that carries no policy must come back `null`,
 * because inheriting the suite default is a distinct rendered state (grey, and
 * showing the suite's numbers) from carrying one of your own.
 */
function toExecutionPolicy(raw: unknown): ExecutionPolicyRef | null {
  const policy = raw as { pass_threshold?: number; runs_per_item?: number } | null | undefined;
  if (!policy) return null;
  const { pass_threshold: passThreshold, runs_per_item: runsPerItem } = policy;
  if (typeof passThreshold !== 'number' || typeof runsPerItem !== 'number') {
    throw new Error(
      `toExecutionPolicy: execution_policy present but not numeric: ${JSON.stringify(policy)}`,
    );
  }
  return { passThreshold, runsPerItem };
}

/** One clause of the `sorting` query param the grids serialise. */
export interface BackendSort {
  field: string;
  direction: 'ASC' | 'DESC';
}

/**
 * The filter shape the SDK's dataset-item mutations accept, derived from the
 * method signature rather than hand-written.
 *
 * `BackendFilter.operator` is a plain `string` (the estate's filters cover more
 * endpoints than this one), while the SDK narrows it to a union, so a direct
 * assignment does not type-check. Casting through this alias keeps the *field
 * names* checked — a typo'd `feild`, or the `type` key the SDK does not accept,
 * still fails the build — which a bare `as never` would silently swallow.
 */
type SdkDatasetItemFilters = NonNullable<
  Parameters<Opik['api']['datasets']['deleteDatasetItems']>[0]
>['filters'];

/** The dashboard widget metric types these tests exercise. */
export type WorkspaceMetricType = 'SPAN_TOKEN_USAGE';
export type MetricInterval = 'HOURLY' | 'DAILY' | 'WEEKLY';

/**
 * Every `MetricType` a project-scoped Time series widget can ask for, in the
 * order the backend enum declares them.
 *
 * Exhaustive on purpose. The seven span-time metrics render SQL that binds the
 * project as a set (`IN :project_ids`); the other thirteen bind the scalar
 * `:project_id`, and R2DBC raises for a bind the rendered SQL does not declare
 * — so which side of that partition a metric falls on is only observable by
 * asking for all of them. Kept as a const array rather than a bare union so a
 * spec can iterate it and assert it drove the whole enum.
 */
export const PROJECT_METRIC_TYPES = [
  'FEEDBACK_SCORES',
  'TRACE_COUNT',
  'TOKEN_USAGE',
  'DURATION',
  'COST',
  'GUARDRAILS_FAILED_COUNT',
  'THREAD_COUNT',
  'THREAD_DURATION',
  'THREAD_FEEDBACK_SCORES',
  'SPAN_FEEDBACK_SCORES',
  'SPAN_COUNT',
  'SPAN_DURATION',
  'SPAN_TOKEN_USAGE',
  'TRACE_AVERAGE_DURATION',
  'TRACE_ERROR_RATE',
  'SPAN_AVERAGE_DURATION',
  'SPAN_COST',
  'SPAN_ERROR_RATE',
  'THREAD_AVERAGE_DURATION',
  'THREAD_COST',
] as const;

export type ProjectMetricType = (typeof PROJECT_METRIC_TYPES)[number];

/** The `breakdown` block a widget sends when the user picks a "Group by". */
export interface MetricBreakdown {
  /** `model`, `provider`, `type`, `name`, `tags`, … — the backend's BreakdownField. */
  field: string;
  /**
   * The series the breakdown aggregates. A usage key (`total_tokens`) for token
   * metrics, a percentile (`p50`) for duration metrics, a feedback-score name
   * for score metrics. Required by those three families — validation answers
   * 422 for a blank one.
   */
  subMetric?: string;
  metadataKey?: string;
}

/** One `{name, data:[{time,value}]}` series of a workspace-metrics answer. */
export interface MetricSeries {
  name: string;
  points: Array<{ time: string; value: number | null }>;
}

/** One attachment as `GET /v1/private/attachment/list` answers it. */
export interface AttachmentRef {
  fileName: string;
  /**
   * Never optional here even though the API type allows it: this is the field
   * the tika detection spec asserts on, and a `?? ''` fallback would turn a
   * missing answer into a passing comparison against the wrong expectation.
   */
  mimeType: string;
  fileSize: number;
  link: string | null;
}

/**
 * The `results` block of a metrics answer, flattened to `{name, points}`.
 *
 * Shared by the workspace and per-project reads: both endpoints answer in the
 * same `{results: [{name, data: [{time, value}]}]}` shape, and a caller that
 * compares one to the other must not be comparing two different mappings of it.
 */
function toMetricSeries(json: unknown): MetricSeries[] {
  const results =
    (json as { results?: Array<{ name?: string; data?: Array<{ time?: string; value?: number | null }> }> } | null)
      ?.results ?? [];
  return results.map((r) => ({
    name: String(r.name ?? ''),
    points: (r.data ?? []).map((p) => ({
      time: String(p.time ?? ''),
      value: p.value ?? null,
    })),
  }));
}

/**
 * The decoded body of a blocking chat completion, or null when the body is not
 * one.
 *
 * "Not one" is every refusal: the endpoint answers an error envelope with the
 * same content type, and a mapper that produced `{model: '', content: '', usage:
 * {}}` for it would let a spec assert about an answer that was never given.
 * `choices` carrying no `message` is the same case — a streamed chunk shape
 * (`delta`) reaching this parser means the caller sent `stream: true`, and the
 * blocking fields it would read are genuinely absent rather than empty.
 */
function toChatCompletionRef(json: unknown): ChatCompletionRef | null {
  const body = json as
    | {
        model?: unknown;
        choices?: Array<{ message?: { content?: unknown } }>;
        usage?: Record<string, unknown>;
      }
    | null;
  const message = body?.choices?.[0]?.message;
  if (!message) return null;
  const usage = body?.usage;
  return {
    model: typeof body?.model === 'string' ? body.model : null,
    content: typeof message.content === 'string' ? message.content : null,
    usage: usage
      ? Object.fromEntries(
          Object.entries(usage).filter((entry): entry is [string, number] => typeof entry[1] === 'number'),
        )
      : null,
  };
}

/**
 * A random OTLP id as lowercase hex — 16 bytes for a trace id, 8 for a span id.
 *
 * Hex rather than raw bytes because that is the form the OTLP/JSON spec and
 * every collector log speaks, so a failure message names an id a reader can
 * search for. `postOtelSpans` converts to base64 on the wire; see its comment
 * for why the two differ.
 */
function randomOtelId(bytes: 8 | 16): string {
  return randomBytes(bytes).toString('hex');
}

/** The protobuf `bytes` encoding of a hex OTLP id. See `postOtelSpans`. */
function hexToBase64(hex: string): string {
  return Buffer.from(hex, 'hex').toString('base64');
}

/**
 * An attribute value that must go on the wire as a proto3 `doubleValue`.
 *
 * Opt-in, and deliberately not "any non-integer number". The plain `number`
 * case below is `intValue` because every numeric attribute Opik reads off an
 * OTel span is a TOKEN COUNT and `extractUsageField` only reads
 * `hasIntValue()` — so inferring the encoding from whether a number happens to
 * be whole would silently change how a usage count is sent the first time a
 * fixture passed `1_000_000.0`, and change it back when the arithmetic that
 * produced it changed. The one attribute that genuinely needs a float is a
 * REPORTED COST (`gen_ai.usage.cost[.amount]`), whose `extractCost` handles
 * `DOUBLE_VALUE`, `INT_VALUE` and `STRING_VALUE` alike — and an amount sent as
 * `intValue` would be truncated to whole dollars, which is a cost assertion
 * passing for the wrong reason rather than a failure. Marking it at the call
 * site keeps that distinction where a reader can see it.
 */
export interface OtelDoubleAttribute {
  readonly otelDouble: number;
}

/** Marks an OTLP attribute value as a proto3 `doubleValue`. See {@link OtelDoubleAttribute}. */
export function otelDouble(value: number): OtelDoubleAttribute {
  return { otelDouble: value };
}

/** One OTLP attribute value a seed may carry. See {@link OtelDoubleAttribute}. */
export type OtelAttributeValue = string | number | OtelDoubleAttribute;

/**
 * One attribute value as proto3 JSON `AnyValue`, shared by both OTLP exporters
 * below so there is exactly one encoder to be right about.
 *
 * Numbers become `intValue` carrying a STRING, not a bare JSON number: proto3
 * JSON represents int64 as a string, and a large count sent as a number
 * overflows silently. A float is reachable only through the explicit
 * {@link otelDouble} marker, for the reason that interface gives.
 */
function toOtelAnyValue(
  value: OtelAttributeValue,
): { intValue: string } | { stringValue: string } | { doubleValue: number } {
  if (typeof value === 'number') {
    return { intValue: String(Math.trunc(value)) };
  }
  if (typeof value === 'string') {
    return { stringValue: value };
  }
  return { doubleValue: value.otelDouble };
}

export function makeBackendClient(apiKey: string | null = null, workspaceName: string | null = null) {
  const env = loadEnvConfig();
  const opik = new Opik({
    apiKey: apiKey ?? env.apiKey ?? undefined,
    workspaceName: workspaceName ?? env.workspace,
    apiUrl: env.apiBaseUrl,
  });

  /**
   * One wire optimization as an `OptimizationRef`.
   *
   * Shared by the by-id read and the list read on purpose. They are two
   * different SQL projections over the same aggregate, and `optimization-total-
   * cost.spec.ts` asserts both against one expectation precisely because they
   * are allowed to disagree — which is only meaningful if the two sides were
   * normalised identically. Two copies of this mapping are two places for a
   * `?? null` to drift into a `?? 0` and quietly turn "the aggregate never ran"
   * into "the run cost nothing".
   */
  const toOptimizationRef = (o: {
    // Optional to match `OptimizationPublic`, which both reads answer with and
    // which marks even `id` optional. `String(undefined)` is what the two
    // inlined copies of this already did; nothing changes but the duplication.
    id?: unknown;
    name?: string | null;
    status?: unknown;
    objectiveName?: string | null;
    datasetName?: string | null;
    numTrials?: number | null;
    baselineObjectiveScore?: number | null;
    bestObjectiveScore?: number | null;
    totalOptimizationCost?: number | null;
  }): OptimizationRef => ({
    id: String(o.id),
    name: o.name ?? '',
    status: String(o.status) as OptimizationStatus,
    objectiveName: o.objectiveName ?? null,
    datasetName: o.datasetName ?? null,
    numTrials: Number(o.numTrials ?? 0),
    baselineObjectiveScore: o.baselineObjectiveScore ?? null,
    bestObjectiveScore: o.bestObjectiveScore ?? null,
    totalOptimizationCost: o.totalOptimizationCost ?? null,
  });

  /**
   * Read one automation rule and PATCH back exactly what was read, with
   * `overrides` applied on top — the edit dialog's own save shape.
   *
   * Shared by `resaveAutomationRuleFromReadBack` (no overrides, asserts 204)
   * and `setAutomationRuleEnabledRaw` (one override, returns the status), so
   * the two cannot drift on the parts that are subtle: `filters` has to be
   * echoed or an omitted null silently clears a filtered rule's filters, and
   * `project_ids` has to come from the read-back's `projects` or the PATCH
   * detaches a multi-project rule from every project but one. See
   * `resaveAutomationRuleFromReadBack` for why each of those matters.
   *
   * Hoisted next to the other closure helpers so both methods can reach it
   * without depending on the not-yet-constructed return object.
   */
  const patchRuleFromReadBack = async (
    ruleId: string,
    projectId: string,
    overrides: { enabled?: boolean } = {},
  ): Promise<RawApiResult> => {
    const read = await rawFetch('GET', `/v1/private/automations/evaluators/${ruleId}`);
    if (read.status !== 200) {
      throw new Error(
        `patchRuleFromReadBack: GET ${ruleId} answered ${read.status}: ${read.message}`,
      );
    }
    const rule = read.json as {
      type?: string;
      name?: string;
      sampling_rate?: number;
      enabled?: boolean;
      trigger_scope?: string;
      filters?: unknown;
      projects?: Array<{ project_id?: string }>;
      code?: unknown;
    };
    const readBackProjectIds = (rule.projects ?? [])
      .map((p) => p.project_id)
      .filter((id): id is string => typeof id === 'string' && id.length > 0);
    const projectIds = readBackProjectIds.length > 0 ? readBackProjectIds : [projectId];
    const { status, message } = await rawFetch(
      'PATCH',
      `/v1/private/automations/evaluators/${ruleId}`,
      {
        body: {
          type: rule.type,
          name: rule.name,
          project_ids: projectIds,
          sampling_rate: rule.sampling_rate,
          enabled: overrides.enabled ?? rule.enabled,
          trigger_scope: rule.trigger_scope,
          ...(rule.filters === undefined ? {} : { filters: rule.filters }),
          code: rule.code,
        },
      },
    );
    return { status, message };
  };

  // Hoisted so the poll helpers (free functions) can call it without depending
  // on the not-yet-constructed return object.
  const localGetOptimization = async (id: string): Promise<OptimizationRef | null> => {
    try {
      return toOptimizationRef(await opik.api.optimizations.getOptimizationById(id));
    } catch (err) {
      if (isNotFoundError(err)) return null;
      throw err;
    }
  };

  /**
   * A REST call that returns the status and body instead of throwing.
   *
   * The typed client raises on any non-2xx and does not surface the response
   * body, but for the filter-validation paths the status *and* the message are
   * the contract under test: an operator the backend cannot serve must answer
   * 400 naming the field and operator, and a malformed filter list must answer
   * 422 — never 500. Same raw-fetch shape as `getProjectStats` below, which
   * exists for the same reason (the pinned SDK can't express the call).
   */
  const rawFetch = async (
    method: 'GET' | 'POST' | 'PATCH' | 'PUT',
    path: string,
    opts: { query?: URLSearchParams; body?: unknown } = {},
  ): Promise<RawApiResult & { json: unknown }> => {
    const headers: Record<string, string> = {
      Accept: 'application/json',
      'Content-Type': 'application/json',
      'Comet-Workspace': env.workspace,
    };
    const key = apiKey ?? env.apiKey;
    if (key) headers['Authorization'] = key;

    const query = opts.query ? `?${opts.query}` : '';
    const res = await fetch(`${env.apiBaseUrl}${path}${query}`, {
      method,
      headers,
      ...(opts.body === undefined ? {} : { body: JSON.stringify(opts.body) }),
    });
    const text = await res.text();
    let json: unknown = null;
    let message = text;
    try {
      json = JSON.parse(text);
      const m = (json as { message?: unknown } | null)?.message;
      if (typeof m === 'string') message = m;
    } catch {
      // Not JSON (an empty 204 body, or an HTML error page) — keep the raw text.
    }
    return {
      status: res.status,
      message,
      json,
      location: res.headers.get('location'),
      workspaceFallback: res.headers.get(WORKSPACE_FALLBACK_HEADER),
    };
  };

  /**
   * The trailing path segment of a create's `Location` header, as an id.
   *
   * `null` rather than `''` when there is no header or no segment to take, so a
   * caller registering teardown can tell "the create did not report an id" from
   * an id it could use — and so a failed create, which carries no `Location` at
   * all, does not produce a plausible-looking empty id that a later delete would
   * quietly 404 on.
   */
  const idFromLocation = (location: string | null | undefined): string | null => {
    if (!location) return null;
    const segment = location.split('?')[0].replace(/\/+$/, '').split('/').pop();
    return segment ? segment : null;
  };

  /**
   * `rawFetch` plus request headers the endpoint reads as arguments.
   *
   * Only the OTLP endpoint needs this so far: it takes the project from a
   * `projectName` HEADER rather than from the body, so a body-only helper cannot
   * express the call at all — and a seed that silently landed in the workspace's
   * default project would be outside the run prefix the teardown sweeps.
   *
   * A separate function rather than an optional argument on `rawFetch` so the
   * ~60 existing call sites keep one obvious signature, and so the reserved
   * headers below are enforced in one place.
   */
  const rawFetchWithHeaders = async (
    method: 'GET' | 'POST' | 'PATCH' | 'PUT',
    path: string,
    extraHeaders: Record<string, string>,
    body?: unknown,
  ): Promise<RawApiResult & { json: unknown }> => {
    const reserved = ['authorization', 'comet-workspace', 'content-type', 'accept'];
    for (const name of Object.keys(extraHeaders)) {
      if (reserved.includes(name.toLowerCase())) {
        throw new Error(
          `rawFetchWithHeaders: '${name}' is owned by the client — overriding it would ` +
            'silently retarget the workspace or the auth identity',
        );
      }
    }
    const headers: Record<string, string> = {
      Accept: 'application/json',
      'Content-Type': 'application/json',
      'Comet-Workspace': env.workspace,
      ...extraHeaders,
    };
    const key = apiKey ?? env.apiKey;
    if (key) headers['Authorization'] = key;

    const res = await fetch(`${env.apiBaseUrl}${path}`, {
      method,
      headers,
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    });
    const text = await res.text();
    let json: unknown = null;
    let message = text;
    try {
      json = JSON.parse(text);
      const m = (json as { message?: unknown } | null)?.message;
      if (typeof m === 'string') message = m;
    } catch {
      // Not JSON (the OTLP endpoint's empty 200 body, or an HTML error page).
    }
    return {
      status: res.status,
      message,
      json,
      location: res.headers.get('location'),
      workspaceFallback: res.headers.get(WORKSPACE_FALLBACK_HEADER),
    };
  };

  /**
   * A seed write whose id the caller chose, expecting 201, retrying 5xx.
   *
   * The ingress in front of the ingest endpoints intermittently answers 502 or
   * 500 in short bursts — roughly 1 write in 20, uncorrelated with payload size
   * (a 0-byte span fails as readily as a 25MB one), and clearing within a few
   * seconds. Without this, every spec that seeds through REST inherits that as
   * flake, and the failure it reports names the suite rather than the burst.
   *
   * Retrying is safe only because these writes are keyed on a caller-supplied
   * id and are upserts on it: a request that actually landed before the gateway
   * gave up is overwritten, not duplicated. 5xx is retried — a 4xx is this
   * suite sending something the API rejects, and repeating it would just delay
   * the message that says so.
   *
   * 429 is the one exception, and it is retried for the opposite reason to the
   * rest of 4xx: it is not a rejection of the request but an instruction to
   * come back, and the request is unchanged and idempotent, so repeating it is
   * the correct response rather than a delayed error. It shows up on a shared
   * cloud workspace when several workers seed at once — the per-user,
   * per-workspace limit counts this suite's writes alongside everyone else's —
   * and the heaviest seeds hit it first: `grouped-pass-rate-experiments` writes
   * 200 assertion results in one batch and failed its seed this way on staging
   * for 2.2.152. Without this it is unfixable flake in a fixture that is doing
   * nothing wrong.
   *
   * The backoff exists because retrying instantly is no retry at all: the three
   * attempts land inside the same burst and all fail.
   */
  const postSeedWrite = async (
    path: string,
    describe: string,
    body: unknown,
    // The single-entity writes answer 201; `/spans/batch` answers 204. Both are
    // "the write landed", so the expectation is a parameter rather than a
    // second near-identical helper.
    expectedStatus = 201,
    // `PUT` for the batch-ingest endpoints that upsert rather than create
    // (`/assertion-results`). Same retry contract: those are idempotent on the
    // ids in the body, which is what makes retrying a 5xx safe.
    method: 'POST' | 'PUT' = 'POST',
  ): Promise<void> => {
    const backoffMs = [1_000, 3_000, 8_000];
    let last: RawApiResult = { status: 0, message: '<no response>', location: null };
    // Counted as requests are made, not inferred from the final status: a 502
    // that retried into a 400 really did cost two requests, and a message that
    // says "1 attempt" sends the reader looking for a burst that was already
    // survived.
    let attempted = 0;

    for (let attempt = 0; attempt <= backoffMs.length; attempt++) {
      attempted++;
      const { status, message, location } = await rawFetch(method, path, { body });
      if (status === expectedStatus) return;
      last = { status, message, location };
      if (status < 500 && status !== 429) break;
      if (attempt < backoffMs.length) {
        await new Promise((r) => setTimeout(r, backoffMs[attempt]));
      }
    }

    throw new Error(
      `${describe}: expected ${expectedStatus}, got ${last.status} after ${attempted} attempt(s): ${last.message}`,
    );
  };

  /**
   * Shared reader for the two `.../feedback-scores/names` endpoints, which
   * answer the same `{ scores: [{ name }] }` shape from different tables.
   *
   * Sorted so a caller can compare against the whole answer rather than hunting
   * its own name inside it — a picker that also listed a decoy is exactly the
   * bug such a check exists to catch, and ordering is not part of the contract.
   */
  const feedbackScoreNames = async (path: string, projectId: string): Promise<string[]> => {
    const { status, message, json } = await rawFetch('GET', path, {
      query: new URLSearchParams({ project_id: projectId }),
    });
    if (status !== 200) {
      throw new Error(`${path} for project ${projectId}: expected 200, got ${status}: ${message}`);
    }
    const body = json as { scores?: Array<{ name?: string }> };
    return (body.scores ?? []).map((s) => String(s.name ?? '')).sort();
  };

  /** Authorization + workspace headers, for calls that bypass `rawFetch`. */
  const workspaceHeaders = (): Record<string, string> => {
    const headers: Record<string, string> = { 'Comet-Workspace': env.workspace };
    const key = apiKey ?? env.apiKey;
    if (key) headers['Authorization'] = key;
    return headers;
  };

  /**
   * The `path` every attachment endpoint wants: the API base URL, base64url.
   *
   * base64url, not base64 — the backend decodes with `Base64.getUrlDecoder()`,
   * which rejects the `+` and `/` a standard encoder emits, and a raw URL is
   * refused outright with `400 Invalid base URL format`.
   */
  const attachmentBasePath = (): string => Buffer.from(env.apiBaseUrl, 'utf-8').toString('base64url');

  /**
   * The generated REST type marks `samplingRate` optional. Defaulting a missing
   * value to 1 would present as "100% of traces", which is indistinguishable
   * from a correctly-configured full-rate rule — so a sampling assertion built
   * on that default could pass while the field was never returned at all.
   * Fail loudly instead.
   */
  const requireSamplingRate = (rate: number | undefined, ruleName: string): number => {
    if (typeof rate !== 'number' || Number.isNaN(rate)) {
      throw new Error(
        `listAutomationRulesForProject: rule '${ruleName}' returned no samplingRate — ` +
          `cannot assert on sampling behaviour.`,
      );
    }
    return rate;
  };

  /**
   * A rule's `filters` as the GET answers them, with absent kept distinct from
   * empty. A shape that is neither absent nor an array is not "no filters" —
   * reporting it as `null` would let a spec asserting that a save preserved a
   * filtered rule pass against a response it could not actually read.
   */
  const readRuleFilters = (
    ruleId: string,
    filters: unknown,
  ): Array<Record<string, unknown>> | null => {
    if (filters === undefined || filters === null) return null;
    if (!Array.isArray(filters)) {
      throw new Error(
        `getAutomationRule: ${ruleId} returned a '${typeof filters}' filters field — ` +
          `cannot be read as a filter list.`,
      );
    }
    // Same reasoning one level down. A caller reads a filter by field/operator/
    // value, so a `null` or primitive element would either throw a bare
    // TypeError deep inside the spec's comparison or compare unequal for a
    // reason that has nothing to do with the behaviour under test. Failing here
    // names the rule and the index instead.
    filters.forEach((filter, index) => {
      if (typeof filter !== 'object' || filter === null || Array.isArray(filter)) {
        throw new Error(
          `getAutomationRule: ${ruleId} returned filters[${index}] as ` +
            `'${filter === null ? 'null' : typeof filter}' — a filter must be an object.`,
        );
      }
    });
    return filters as Array<Record<string, unknown>>;
  };

  /**
   * One rule log line, from either read path below.
   *
   * Shared so the SDK-backed read and the `trace_id`-filtered raw read cannot
   * disagree about how a line is reduced — the whole point of the scoped read is
   * that its rows are a SUBSET of the unscoped ones, and a spec comparing the
   * two is comparing these objects.
   */
  const readRuleLogItem = (
    level: unknown,
    message: unknown,
    markers: unknown,
  ): AutomationRuleLogRef => {
    const marker =
      typeof markers === 'object' && markers !== null
        ? (markers as Record<string, unknown>)[AUTOMATION_LOG_TRACE_MARKER]
        : undefined;
    return {
      level: String(level ?? ''),
      message: String(message ?? ''),
      traceId: typeof marker === 'string' && marker !== '' ? marker : null,
    };
  };

  /**
   * One `OnlineScoringStatus` entry, with every field required.
   *
   * See {@link OnlineScoringStatusRef} for why nothing here is defaulted: each
   * absent field would present as a specific, legitimate answer the endpoint did
   * not give, and the states it distinguishes (retrying with an attempt count vs
   * failed with none) are exactly what a spec here asserts.
   */
  const readScoringStatus = (raw: unknown, traceId: string, index: number): OnlineScoringStatusRef => {
    const where = `getTraceScoringStatuses: trace ${traceId} entry [${index}]`;
    if (typeof raw !== 'object' || raw === null || Array.isArray(raw)) {
      throw new Error(`${where} is not an object: ${JSON.stringify(raw)}`);
    }
    const entry = raw as Record<string, unknown>;
    const requireString = (key: string): string => {
      const value = entry[key];
      if (typeof value !== 'string' || value === '') {
        throw new Error(`${where} carried no '${key}': ${JSON.stringify(raw)}`);
      }
      return value;
    };
    const requireNumber = (key: string): number => {
      const value = entry[key];
      if (typeof value !== 'number' || Number.isNaN(value)) {
        throw new Error(`${where} carried no numeric '${key}': ${JSON.stringify(raw)}`);
      }
      return value;
    };
    const state = requireString('state');
    if (state !== 'retrying' && state !== 'failed' && state !== 'skipped') {
      throw new Error(`${where} carried an unknown state '${state}': ${JSON.stringify(raw)}`);
    }
    const suiteAssertion = entry['suite_assertion'];
    if (typeof suiteAssertion !== 'boolean') {
      throw new Error(`${where} carried no boolean 'suite_assertion': ${JSON.stringify(raw)}`);
    }
    return {
      ruleId: requireString('rule_id'),
      suiteAssertion,
      state,
      reason: requireString('reason'),
      attempt: requireNumber('attempt'),
      maxAttempts: requireNumber('max_attempts'),
    };
  };

  // Hoisted so pollTraceForFeedbackScore (a free function) can call it without
  // depending on the not-yet-constructed return object.
  const localGetTrace = async (traceId: string): Promise<TraceDetail | null> => {
    try {
      const t = await opik.api.traces.getTraceById(traceId);
      return {
        id: String(t.id),
        name: t.name ?? '',
        projectId: String(t.projectId ?? ''),
        feedbackScores: (t.feedbackScores ?? []).map((fs) => ({
          name: fs.name,
          value: Number(fs.value),
          reason: fs.reason ?? null,
          source: String(fs.source),
        })),
        input: (t.input as Record<string, unknown> | undefined) ?? null,
      };
    } catch (err) {
      if (isNotFoundError(err)) return null;
      throw err;
    }
  };

  // Hoisted for the same reason as `localGetTrace`: the span poller is a free
  // function and cannot reach the not-yet-constructed return object.
  const localGetSpan = async (spanId: string): Promise<SpanDetail | null> => {
    try {
      const s = await withReadRetry(() => opik.api.spans.getSpanById(spanId));
      return {
        id: String(s.id),
        name: s.name ?? '',
        traceId: String(s.traceId ?? ''),
        feedbackScores: (s.feedbackScores ?? []).map((fs) => ({
          name: fs.name,
          value: Number(fs.value),
          reason: fs.reason ?? null,
          source: String(fs.source),
        })),
        output: s.output ?? null,
      };
    } catch (err) {
      if (isNotFoundError(err)) return null;
      throw err;
    }
  };

  /**
   * Every span of a project with the whole set of fields a tracker writes —
   * the one read behind `listTrackedSpans` and `waitForNamedSpans`.
   *
   * Shared rather than copied because the two differ only in whether they wait:
   * a second copy of this mapping would be a second place for a `?? null` to
   * drift into a `?? 0`, and the waiting caller is a SEED, so a field that went
   * missing only on its side would turn a failed export into a silently
   * half-built fixture.
   *
   * `withRateLimitRetry`, for the reason `listSpanIdsPage` takes it: paging a
   * whole project is a burst of reads against a per-workspace limit
   * (`getSpans:{workspaceId}`), and this is the read a spec polls while waiting
   * for a seed to become queryable — so on a shared cloud workspace it is the
   * likeliest caller to meet a 429. Unretried, that 429 surfaces from inside
   * the caller's `expect.poll` and fails the test outright, which reads exactly
   * like the spans never arriving.
   */
  const listTrackedSpansFor = async (projectId: string): Promise<TrackedSpanRef[]> => {
    const content = await withRateLimitRetry(() =>
      fetchAllPages(
        (page) =>
          opik.api.spans.getSpansByProject({
            projectId,
            page,
            size: 100,
          }),
        100,
      ),
    );
    return content.map((s) => ({
      id: String(s.id ?? ''),
      name: s.name ?? '',
      traceId: String(s.traceId ?? ''),
      parentSpanId: s.parentSpanId ? String(s.parentSpanId) : null,
      type: s.type ?? null,
      tags: s.tags ?? null,
      model: s.model ?? null,
      provider: s.provider ?? null,
      usage: s.usage ?? null,
      totalEstimatedCost: s.totalEstimatedCost ?? null,
      input: (s.input ?? null) as Record<string, unknown> | null,
      output: (s.output ?? null) as Record<string, unknown> | null,
      metadata: (s.metadata ?? null) as Record<string, unknown> | null,
      errorInfo: s.errorInfo
        ? {
            exceptionType: s.errorInfo.exceptionType,
            message: s.errorInfo.message ?? null,
          }
        : null,
    }));
  };

  /**
   * Every library prompt in `projectId` named exactly `name`.
   *
   * Hoisted for the same reason as `localGetTrace`, one caller closer: both
   * `listPromptsByName` and `getPromptByName` below answer from it, and the
   * estate's client methods are self-contained (nothing else in here calls
   * `this`), so sharing through a closure is how the two stay one query.
   *
   * The endpoint's `name` is a partial match, so the exact re-check is what
   * keeps a neighbouring `…-chat` prompt out of a `…` lookup's answer.
   */
  const localListPromptsByName = async (
    name: string,
    projectId?: string,
  ): Promise<LibraryPromptRef[]> => {
    const page = await opik.api.prompts.getPrompts({
      name,
      size: 50,
      ...(projectId ? { projectId } : {}),
    });
    return (page.content ?? [])
      .filter((p) => p.name === name)
      .map((p) => ({
        id: String(p.id ?? ''),
        name: p.name,
        templateStructure: p.templateStructure ?? null,
        versionCount: p.versionCount ?? null,
      }));
  };

  return {
    /**
     * Seeds a dashboard through the SDK's dashboards client.
     *
     * `config` carries the minimum shape the create operation validates — the
     * specs using this filter the list and never render a widget.
     */
    async createDashboard(args: {
      name: string;
      description: string;
    }): Promise<DashboardRef> {
      const created = await opik.api.dashboards.createDashboard({
        name: args.name,
        description: args.description,
        config: {
          version: 1,
          layout: { type: 'grid', columns: 24, rowHeight: 10 },
          widgets: [],
        },
      });
      const id = (created as { id?: unknown } | null)?.id;
      if (typeof id !== 'string') {
        throw new Error(`createDashboard(${args.name}) returned no id`);
      }
      return { id, name: args.name, description: args.description };
    },

    /**
     * `GET /v1/private/dashboards/{id}`, flattened to every stored widget's
     * type, section and own `config` — the read that says what a widget dialog
     * actually SAVED, as opposed to what the page happens to be rendering.
     *
     * Through `rawFetch` because `config` is a `JsonNode` on the wire and the
     * pinned SDK types it as an opaque value. The widget `config` is handed
     * back as the record it is rather than decoded, because it is a per-type
     * shape — a markdown widget's `content`, a time-series widget's metric and
     * scope — that no single typed accessor can express; each caller reads its
     * own field.
     *
     * Flattened ACROSS sections rather than per-section (unlike
     * `getInsightsView`, which keeps the section structure because its callers
     * assert section order): a widget's section is carried on the widget here
     * so a caller can still tell "two widgets in one section" from "one in
     * each", while the common question — how many widgets exist at all —
     * stays a single length check. A dashboard whose `config` has no
     * `sections` array throws rather than reading as empty: "saved nothing"
     * and "this read cannot see what was saved" are different failures.
     *
     * Why a server-side read matters here at all: the dashboard page keeps its
     * widgets in a client store and autosaves them, so a widget can render
     * perfectly from memory while the write that was supposed to persist it
     * silently dropped or mangled its config. A reload catches some of that;
     * only this read can say the stored value is the exact string that was
     * typed. Callers must wait for the page to report the save first — this
     * read is otherwise racing it.
     */
    async getDashboardWidgets(
      id: string,
    ): Promise<Array<{ sectionId: string; type: string; config: Record<string, unknown> }>> {
      const { status, message, json } = await rawFetch('GET', `/v1/private/dashboards/${id}`);
      if (status !== 200) {
        throw new Error(`getDashboardWidgets(${id}): answered ${status}: ${message}`);
      }
      const config = ((json ?? {}) as { config?: unknown }).config as
        | { sections?: Array<{ id?: unknown; widgets?: Array<Record<string, unknown>> }> }
        | undefined;
      if (!Array.isArray(config?.sections)) {
        throw new Error(
          `getDashboardWidgets(${id}): 200 carried no config.sections array — ` +
            'cannot tell a dashboard that saved no widgets from one this read cannot see.',
        );
      }
      return config.sections.flatMap((section) =>
        // A section the backend stored without `widgets` contributes nothing
        // rather than throwing: an empty section is a legitimate state (every
        // new dashboard opens with one), and only the whole-dashboard shape
        // above is a sign this read is looking in the wrong place.
        (section.widgets ?? []).map((widget) => ({
          sectionId: String(section.id ?? ''),
          type: String(widget.type ?? ''),
          config: (widget.config ?? {}) as Record<string, unknown>,
        })),
      );
    },

    /**
     * A dashboard does not hang off a project, so no project delete reaches
     * it. `global-teardown` sweeps dashboards by run prefix, but only at the
     * end of the run — a spec that builds one deletes it per-test.
     */
    async deleteDashboard(id: string): Promise<void> {
      try {
        await opik.api.dashboards.deleteDashboard(id);
      } catch (err) {
        if (!isNotFoundError(err)) throw err;
      }
    },

    /**
     * `POST /v1/private/dashboards`, reporting the STATUS instead of throwing.
     *
     * `createDashboard` above throws on anything but a success, which is what a
     * seed wants. A spec whose subject is which status a create answers cannot
     * use it: the failure would arrive as a rejected promise carrying the SDK's
     * own wording, and a test that must distinguish 201 from 409 would be
     * asserting on an exception message. So this returns the status as data.
     *
     * The id comes out of the `Location` header rather than the body, because
     * that is the one place a create is contractually required to put it
     * (`createDashboard`'s OpenAPI declares the header `required = true`) — and
     * because a caller needs the id to register teardown even for a response it
     * is about to assert was NOT a success.
     *
     * `projectId` is optional, and its absence is a distinct case rather than a
     * default: the resource stamps `scope: workspace` either way, so what
     * `project_id` changes is which project the dashboard is FILED under while
     * remaining workspace-scoped. A name-collision spec needs both — two
     * dashboards in different projects, and two with no project at all.
     */
    async createDashboardRaw(args: {
      name: string;
      projectId?: string;
      description?: string;
    }): Promise<RawApiResult & { id: string | null }> {
      const { status, message, location } = await rawFetch('POST', '/v1/private/dashboards', {
        body: {
          name: args.name,
          ...(args.projectId ? { project_id: args.projectId } : {}),
          ...(args.description ? { description: args.description } : {}),
          config: {
            version: 1,
            layout: { type: 'grid', columns: 24, rowHeight: 10 },
            widgets: [],
          },
        },
      });
      return { status, message, location, id: idFromLocation(location) };
    },

    /**
     * `PATCH /v1/private/dashboards/{id}` with nothing but a new name — the
     * rename, reporting its status rather than throwing, for the same reason
     * `createDashboardRaw` does.
     *
     * A rename is worth driving separately from a create because it took the
     * same uniqueness check and could regress on its own: `DashboardService`
     * runs create and update through different statements, so a constraint
     * restored on one would not show up in the other.
     */
    async renameDashboardRaw(id: string, name: string): Promise<RawApiResult> {
      const { status, message, location } = await rawFetch(
        'PATCH',
        `/v1/private/dashboards/${id}`,
        { body: { name } },
      );
      return { status, message, location };
    },

    /**
     * The top-level field names of `GET /v1/private/dashboards/{id}`.
     *
     * For asserting a field is ABSENT, which no typed accessor can express: the
     * pinned SDK model simply has no `slug` property, so a read through it would
     * report "no slug" for a payload that carried one. The wire keys are the
     * only place that question can be answered.
     *
     * Throws on a non-200 rather than returning an empty list — "the dashboard
     * has no fields" would otherwise satisfy an absence assertion.
     */
    async getDashboardFieldNames(id: string): Promise<string[]> {
      const { status, message, json } = await rawFetch('GET', `/v1/private/dashboards/${id}`);
      if (status !== 200) {
        throw new Error(`getDashboardFieldNames(${id}): answered ${status}: ${message}`);
      }
      if (json === null || typeof json !== 'object' || Array.isArray(json)) {
        throw new Error(
          `getDashboardFieldNames(${id}): 200 carried ${JSON.stringify(json)}, not an object — ` +
            'cannot tell an absent field from a body this read cannot see.',
        );
      }
      return Object.keys(json as Record<string, unknown>);
    },

    /**
     * `POST /v1/private/insights-views`, reporting the status — the
     * project-scoped twin of `createDashboardRaw`, and raw for the same reason.
     */
    async createInsightsViewRaw(args: {
      name: string;
      projectId: string;
    }): Promise<RawApiResult & { id: string | null }> {
      const { status, message, location } = await rawFetch('POST', '/v1/private/insights-views', {
        body: {
          name: args.name,
          project_id: args.projectId,
          // The type the project page's own create dialog sends — see
          // `createInsightsView` for why a seed should match it.
          type: 'multi_project',
          config: { version: 1, sections: [], lastModified: Date.now() },
        },
      });
      return { status, message, location, id: idFromLocation(location) };
    },

    /**
     * `POST /v1/private/insights-views` — a dashboard that belongs to one
     * project, which is what the project Dashboards page reads and writes.
     *
     * A different collection from `createDashboard` above, not a parameter of
     * it: that one posts to `/v1/private/dashboards` and the backend stamps
     * `scope: workspace`, which is what the workspace Dashboards list shows.
     * Passing a `projectId` there would not move it. The two scopes are exactly
     * what a scoping spec has to be able to seed independently.
     *
     * `sections: []` rather than the `widgets` shape `createDashboard` uses: an
     * insights view is rendered by the project page, and `DashboardContent`
     * reads `config.sections`. A caller that wants the page to show something
     * identifiable passes a section of its own.
     *
     * Each section is completed to the full `DashboardSection` shape and the
     * config to the full `DashboardState` — `layout` and `lastModified` are
     * required by both, and the backend does not supply the defaults. Omitting
     * them stores a view the app then has to cope with: `areSectionsEqual`
     * hands `section.layout` to `areLayoutsEqual`, which reads `prev.length`
     * unguarded, and the unmount path in `useDashboardPersistence` only skips
     * that comparison when `lastModified === 0` — an absent one is `undefined`,
     * which is not `0`, so the guard does not fire and the unguarded read
     * happens anyway. A seed should look like what the product's
     * own create dialog writes, not like the minimum the API will accept.
     */
    async createInsightsView(args: {
      name: string;
      projectId: string;
      sections?: Array<{
        id: string;
        title: string;
        widgets: unknown[];
        layout?: unknown[];
      }>;
    }): Promise<InsightsViewRef> {
      const created = await opik.api.insightsViews.createInsightsView({
        name: args.name,
        projectId: args.projectId,
        // The type the project page's own create dialog sends. The picker filters
        // its list on it, so a view seeded without it is invisible there — which
        // would read as the scoping under test rather than as a bad seed.
        type: 'multi_project',
        config: {
          version: 1,
          sections: (args.sections ?? []).map((s) => ({
            ...s,
            layout: s.layout ?? [],
          })),
          lastModified: Date.now(),
        },
      });
      const id = created.id;
      if (typeof id !== 'string') {
        throw new Error(`createInsightsView(${args.name}) returned no id`);
      }
      return {
        id,
        name: args.name,
        projectId: created.projectId ?? null,
        scope: created.scope ?? null,
      };
    },

    /**
     * `GET /v1/private/insights-views` — the read the project page's view picker
     * issues, with the same `project_id` narrowing.
     *
     * `projectId` is optional because its absence is itself a case worth
     * driving: the unscoped read is what a shared link resolves against, and the
     * difference between the two is the scoping this exists to check.
     */
    async listInsightsViews(args: { projectId?: string } = {}): Promise<InsightsViewRef[]> {
      const content = await fetchAllPages(
        (page) =>
          opik.api.insightsViews.findInsightsViews({
            ...(args.projectId ? { projectId: args.projectId } : {}),
            page,
            size: 100,
          }),
        100,
      );
      return content.map((d) => ({
        id: String(d.id ?? ''),
        name: d.name,
        projectId: d.projectId ?? null,
        scope: d.scope ?? null,
      }));
    },

    /**
     * `GET /v1/private/insights-views/{id}` — the read a shared link resolves,
     * and the only one that carries the stored `config`.
     *
     * Returns null for a view that is not there, so a caller can assert a
     * deletion took effect; anything else throws. The config is decoded into
     * `sections` here rather than handed back raw, because `config` is a
     * `JsonNode` on the wire and every caller wants the same three facts out of
     * it — the section order, each section's id, and which widgets are in it.
     *
     * A section the backend stored without `widgets` comes back as an empty
     * list rather than being skipped: "the section exists and holds nothing" and
     * "the section is missing" are different failures, and a spec comparing
     * widget counts per section must be able to tell them apart.
     */
    async getInsightsView(id: string): Promise<InsightsViewDetail | null> {
      try {
        const view = await withReadRetry(() => opik.api.insightsViews.getInsightsViewById(id));
        const config = (view.config ?? {}) as {
          sections?: Array<{
            id?: unknown;
            title?: unknown;
            widgets?: Array<{ title?: unknown; generatedTitle?: unknown }>;
          }>;
        };
        return {
          id: String(view.id ?? ''),
          name: view.name,
          projectId: view.projectId ?? null,
          scope: view.scope ?? null,
          type: view.type ?? null,
          sections: (config.sections ?? []).map((section) => ({
            id: String(section.id ?? ''),
            title: String(section.title ?? ''),
            // A widget's own `title` when it has one, the title the app
            // generated for it otherwise — the config stores both, and the
            // header renders `title || generatedTitle`, so this is the string a
            // reader of the page would see.
            widgetTitles: (section.widgets ?? []).map((widget) =>
              String(widget.title || widget.generatedTitle || ''),
            ),
          })),
        };
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    /**
     * Every widget an insights view's stored `config` holds, in section order
     * and then in each section's own widget order, with each config raw.
     *
     * The companion to `getInsightsView` above: that one answers "which widgets
     * are in which section", this one answers "what is stored IN a widget".
     * They are separate reads rather than one wider mapper so that neither
     * spec pays for the other's payload — a copy-of-a-template assertion
     * compares a dozen widget titles across three sections and never looks at a
     * config, while an auto-save assertion compares one config in full and does
     * not care which section it is in.
     *
     * Flattened across sections rather than nested, because a widget id is
     * unique within a view: the caller already knows which widget it seeded and
     * wants that one, not a walk down the section tree. A widget stored without
     * a `type` or `title` comes back with null rather than being skipped — a
     * save that dropped a widget's type is a real failure, and it must be
     * visible as one rather than as a missing list entry.
     *
     * Returns null for a view that is not there, the same as `getInsightsView`,
     * so a caller can tell "the view is gone" from "the view holds no widgets".
     */
    async listInsightsViewWidgets(id: string): Promise<InsightsViewWidgetRef[] | null> {
      try {
        const view = await withReadRetry(() => opik.api.insightsViews.getInsightsViewById(id));
        const config = (view.config ?? {}) as {
          sections?: Array<{
            widgets?: Array<{
              id?: unknown;
              type?: unknown;
              title?: unknown;
              config?: unknown;
            }>;
          }>;
        };
        return (config.sections ?? []).flatMap((section) =>
          (section.widgets ?? []).map((widget) => ({
            id: String(widget.id ?? ''),
            type: typeof widget.type === 'string' ? widget.type : null,
            title: typeof widget.title === 'string' ? widget.title : null,
            config: (widget.config ?? {}) as Record<string, unknown>,
          })),
        );
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    /**
     * Nothing cascades to an insights view: it outlives the project it names,
     * and `global-teardown`'s prefix sweep only knows the workspace-scoped
     * `/dashboards` collection. So a spec that seeds one must delete it.
     */
    async deleteInsightsView(id: string): Promise<void> {
      try {
        await opik.api.insightsViews.deleteInsightsView(id);
      } catch (err) {
        if (!isNotFoundError(err)) throw err;
      }
    },

    async createProject(name: string, description?: string): Promise<void> {
      await opik.api.projects.createProject({
        name,
        ...(description ? { description } : {}),
      });
    },

    /**
     * `POST /v1/private/projects` reporting its own status and error envelope
     * instead of throwing.
     *
     * The typed `createProject` above raises on any non-2xx and surfaces
     * neither the status nor the body, so it cannot express a spec whose
     * subject IS the refusal. And the refusal's envelope is the contract here:
     * bean-validation failures answer `{"errors":[…]}` (opik#9308 put a
     * `@Size` on `Project.name`), while the rest of this API answers
     * `{"message":…}` — a difference the frontend's own error reader is
     * sensitive to, so a spec about what the user is told has to be able to see
     * which one came back.
     *
     * Neither `errors` nor `message` is defaulted, and both are `null` when the
     * body did not carry that key — never `[]` and never `''`. "The response
     * said nothing" and "the response said this" are different answers, and
     * collapsing them would let the first satisfy a comparison; which of the two
     * keys came back is itself the thing a spec about the user's feedback is
     * asserting, because `useProjectCreateMutation` reads only `message`.
     */
    async createProjectRaw(
      name: string,
      description?: string,
    ): Promise<{
      status: number;
      /** The `errors` array of a bean-validation refusal, or null. */
      errors: string[] | null;
      /** The body's own `message` field, or null when it carried none. */
      message: string | null;
      /** The raw response body, for a failure message that names what came back. */
      body: string;
      location: string | null;
    }> {
      const { status, message, json, location } = await rawFetch(
        'POST',
        '/v1/private/projects',
        { body: { name, ...(description ? { description } : {}) } },
      );
      const raw = (json as { errors?: unknown } | null)?.errors;
      const envelope = (json as { message?: unknown } | null)?.message;
      return {
        status,
        errors:
          Array.isArray(raw) && raw.every((e) => typeof e === 'string') ? (raw as string[]) : null,
        message: typeof envelope === 'string' ? envelope : null,
        // `rawFetch` falls back to the whole body text when there is no
        // `message` field, which is exactly what a diagnostic wants here.
        body: message,
        location: location ?? null,
      };
    },

    async deleteProject(id: string): Promise<void> {
      try {
        await opik.api.projects.deleteProjectById(id);
      } catch (err) {
        if (isNotFoundError(err)) return;
        throw err;
      }
    },

    async getProject(id: string): Promise<ProjectRef | null> {
      try {
        const p = await opik.api.projects.getProjectById(id);
        return { id: String(p.id), name: p.name as string };
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    async listProjectsWithPrefix(prefix: string): Promise<ProjectRef[]> {
      const page = await opik.api.projects.findProjects({ name: prefix, size: 500 });
      const content = page.content ?? [];
      return content
        .filter((p) => typeof p.name === 'string' && p.name.startsWith(prefix))
        .map((p) => ({ id: String(p.id), name: p.name as string }));
    },

    // ---- Sweep support for entity types outside the experiment/dataset/
    // project trio above — used by global-setup's orphan sweep and
    // global-teardown to clean up dashboards/queues/prompts/eval-rules/
    // alerts/optimizations seeded by the workspace-role permission suite,
    // which (unlike experiments/datasets) don't reuse an existing sweep path.

    async listDashboardsWithPrefix(prefix: string): Promise<ProjectRef[]> {
      const content = await fetchAllPages((page) => opik.api.dashboards.findDashboards({ name: prefix, size: 500, page }), 500);
      return content
        .filter((d) => typeof d.name === 'string' && d.name.startsWith(prefix))
        .map((d) => ({ id: String(d.id), name: d.name as string }));
    },

    async deleteDashboardsBatch(ids: string[]): Promise<void> {
      if (ids.length === 0) return;
      await opik.api.dashboards.deleteDashboardsBatch({ ids });
    },

    async listAnnotationQueuesWithPrefix(prefix: string): Promise<ProjectRef[]> {
      const content = await fetchAllPages((page) => opik.api.annotationQueues.findAnnotationQueues({ name: prefix, size: 500, page }), 500);
      return content
        .filter((q) => typeof q.name === 'string' && q.name.startsWith(prefix))
        .map((q) => ({ id: String(q.id), name: q.name as string }));
    },

    async deleteAnnotationQueuesBatch(ids: string[]): Promise<void> {
      if (ids.length === 0) return;
      await opik.api.annotationQueues.deleteAnnotationQueueBatch({ ids });
    },

    async listPromptsWithPrefix(prefix: string): Promise<ProjectRef[]> {
      const content = await fetchAllPages((page) => opik.api.prompts.getPrompts({ name: prefix, size: 500, page }), 500);
      return content
        .filter((p) => typeof p.name === 'string' && p.name.startsWith(prefix))
        .map((p) => ({ id: String(p.id), name: p.name as string }));
    },

    async deletePromptsBatch(ids: string[]): Promise<void> {
      if (ids.length === 0) return;
      await opik.api.prompts.deletePromptsBatch({ ids });
    },

    // `projectId` is optional here — an eval rule created against the
    // workspace-role suite's anchor project doesn't need it re-supplied to
    // be deleted by id, and rules don't cascade with their project's own
    // deletion (see automationRulesCleanup fixture's doc comment).
    async listAutomationRuleEvaluatorsWithPrefix(prefix: string): Promise<ProjectRef[]> {
      const content = await fetchAllPages((page) => opik.api.automationRuleEvaluators.findEvaluators({ name: prefix, size: 500, page }), 500);
      return content
        .filter((r) => typeof r.name === 'string' && r.name.startsWith(prefix))
        .map((r) => ({ id: String(r.id), name: r.name as string }));
    },

    async deleteAutomationRuleEvaluatorsBatch(ids: string[]): Promise<void> {
      if (ids.length === 0) return;
      await opik.api.automationRuleEvaluators.deleteAutomationRuleEvaluatorBatch({ body: { ids } });
    },

    // findAlerts has no name filter — filtered client-side like the rest, and
    // paginated through every alert in the workspace (not just `cuj-`-
    // prefixed ones), since there's no server-side filter to shrink the set.
    async listAlertsWithPrefix(prefix: string): Promise<ProjectRef[]> {
      const content = await fetchAllPages((page) => opik.api.alerts.findAlerts({ size: 500, page }), 500);
      return content
        .filter((a) => typeof a.name === 'string' && a.name.startsWith(prefix))
        .map((a) => ({ id: String(a.id), name: a.name as string }));
    },

    // Alerts scoped to one project, for teardown that cannot lean on a name
    // prefix: the alert form generates names itself from the selected
    // triggers, so a UI-created alert may carry no test namespace at all.
    // Same workspace-wide page as listAlertsWithPrefix — findAlerts has no
    // server-side project filter either — but `project_id` is on the payload,
    // so the filter is exact rather than a string guess.
    async listAlertsInProject(projectId: string): Promise<ProjectRef[]> {
      const content = await fetchAllPages((page) => opik.api.alerts.findAlerts({ size: 500, page }), 500);
      return content
        .filter((a) => a.projectId === projectId)
        .map((a) => ({ id: String(a.id), name: String(a.name ?? '') }));
    },

    async deleteAlertsBatch(ids: string[]): Promise<void> {
      if (ids.length === 0) return;
      await opik.api.alerts.deleteAlertBatch({ ids });
    },

    /**
     * Write an alert and report the status and message instead of throwing.
     *
     * `POST` creates, `PUT` updates the alert the body's `id` names. Both go
     * through `rawFetch` rather than the pinned SDK for the same reason
     * `datasetItemMutationStatus` does: the negative paths ARE the contract
     * here, and the typed client raises on any non-2xx while discarding the
     * body — but the message is what says which key of which config type was
     * rejected, and "rejected for the wrong reason" is indistinguishable from
     * "rejected" without it.
     *
     * The body is assembled in snake_case by hand rather than relying on the
     * SDK's naming strategy, because a `config_value` here can carry the legacy
     * `window_seconds` key, which no generated type declares.
     */
    async writeAlert(method: 'POST' | 'PUT', alert: AlertWrite): Promise<RawApiResult> {
      const path = method === 'POST' ? '/v1/private/alerts' : `/v1/private/alerts/${alert.id}`;
      const { status, message } = await rawFetch(method, path, {
        body: {
          id: alert.id,
          name: alert.name,
          enabled: alert.enabled ?? true,
          alert_type: 'general',
          project_id: alert.projectId,
          webhook: { url: alert.webhookUrl },
          triggers: alert.triggers.map((trigger) => ({
            event_type: trigger.eventType,
            trigger_configs: trigger.triggerConfigs.map((config) => ({
              type: config.type,
              config_value: config.configValue,
            })),
          })),
        },
      });
      return { status, message };
    },

    /**
     * One alert by id, down to its trigger configs, or null when it is gone.
     *
     * Read through `rawFetch` so the config map arrives exactly as the server
     * spells it: the read-side normalisation adds a `window` key alongside a
     * stored `window_seconds`, and the pinned SDK's `configValue` type would
     * have to know both spellings to carry them through.
     */
    async getAlert(id: string): Promise<AlertDetail | null> {
      const { status, message, json } = await rawFetch('GET', `/v1/private/alerts/${id}`);
      if (status === 404) return null;
      if (status !== 200) {
        throw new Error(`getAlert('${id}'): expected 200 or 404, got ${status}: ${message}`);
      }
      const alert = json as {
        id?: string;
        name?: string;
        enabled?: boolean;
        triggers?: Array<{
          event_type?: string;
          trigger_configs?: Array<{
            type?: string;
            config_value?: Record<string, string>;
            group_index?: number | null;
          }>;
        }>;
      };
      // Not defaulted: an alert that reads back without an `enabled` flag is a
      // broken response, and `?? true` would present it as the value every
      // round-trip assertion here is looking for.
      if (typeof alert.enabled !== 'boolean') {
        throw new Error(
          `getAlert('${id}'): 200 response carried no boolean 'enabled' — cannot assert on it.`,
        );
      }
      return {
        id: String(alert.id ?? ''),
        name: String(alert.name ?? ''),
        enabled: alert.enabled,
        triggers: (alert.triggers ?? []).map((trigger) => ({
          eventType: String(trigger.event_type ?? ''),
          triggerConfigs: (trigger.trigger_configs ?? []).map((config) => ({
            type: String(config.type ?? ''),
            configValue: config.config_value ?? {},
            // Carried only when the server sent one: a config with no group is
            // not a config in group 0.
            ...(config.group_index === null || config.group_index === undefined
              ? {}
              : { groupIndex: config.group_index }),
          })),
        })),
      };
    },

    async listOptimizationsWithPrefix(prefix: string): Promise<ProjectRef[]> {
      const content = await fetchAllPages((page) => opik.api.optimizations.findOptimizations({ name: prefix, size: 500, page }), 500);
      return content
        .filter((o) => typeof o.name === 'string' && o.name.startsWith(prefix))
        .map((o) => ({ id: String(o.id), name: o.name as string }));
    },

    async deleteOptimizationsBatch(ids: string[]): Promise<void> {
      if (ids.length === 0) return;
      await opik.api.optimizations.deleteOptimizationsById({ ids });
    },

    async listDatasetsWithPrefix(prefix: string): Promise<DatasetRef[]> {
      const page = await opik.api.datasets.findDatasets({ name: prefix, size: 500 });
      const content = page.content ?? [];
      return content
        .filter((d) => typeof d.name === 'string' && d.name.startsWith(prefix))
        .map((d) => ({
          id: String(d.id),
          name: d.name as string,
          description: d.description ?? null,
        }));
    },

    async findDatasetByName(name: string, projectName?: string): Promise<DatasetRef | null> {
      try {
        const dataset = await opik.api.datasets.getDatasetByIdentifier({
          datasetName: name,
          ...(projectName ? { projectName } : {}),
        });
        return {
          id: String(dataset.id),
          name: dataset.name,
          description: dataset.description ?? null,
        };
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    async deleteDataset(id: string): Promise<void> {
      try {
        await opik.api.datasets.deleteDataset(id);
      } catch (err) {
        if (isNotFoundError(err)) return;
        throw err;
      }
    },

    /**
     * `POST /v1/private/datasets` — the create the Create-dataset sidebar makes,
     * with the status returned rather than thrown on.
     *
     * Through `rawFetch` and not the pinned SDK for the usual two reasons at
     * once. The refusal half is the subject: since opik#9659 a dataset name is
     * unique per PROJECT, so the same name in a second project must be accepted
     * (201) while a repeat inside one project must still be refused (409) — and
     * a helper that threw on the 409 could not asserted it. And `project_id` is
     * what decides which of the two happens, so it has to be sendable.
     *
     * The new dataset's id appears only in `Location`; the endpoint answers 201
     * with no body.
     */
    async createDatasetRaw(args: {
      name: string;
      description?: string;
      /** Omitted entirely when absent — the backend then files it under Default Project. */
      projectId?: string;
    }): Promise<RawApiResult> {
      const { status, message, location } = await rawFetch('POST', '/v1/private/datasets', {
        body: {
          name: args.name,
          ...(args.description === undefined ? {} : { description: args.description }),
          ...(args.projectId === undefined ? {} : { project_id: args.projectId }),
        },
      });
      return { status, message, location };
    },

    /**
     * `POST /v1/private/datasets/retrieve` — address a dataset by NAME, with the
     * status, the resolved identity and the deprecation header all reported.
     *
     * See {@link RetrievedDatasetRef} for why this exists alongside
     * `findDatasetByName`: that one answers "the dataset, or nothing", which
     * cannot express the 409 a name living in two projects now produces.
     *
     * `projectName` is omitted from the body entirely when absent rather than
     * sent as null, because the two are different requests: a name-only address
     * goes straight to the workspace-wide lookup, while naming a project scopes
     * the lookup and only falls back when that project holds no such name.
     */
    async retrieveDatasetByName(args: {
      datasetName: string;
      projectName?: string;
    }): Promise<RetrievedDatasetRef> {
      const { status, message, json, workspaceFallback } = await rawFetch(
        'POST',
        '/v1/private/datasets/retrieve',
        {
          body: {
            dataset_name: args.datasetName,
            ...(args.projectName === undefined ? {} : { project_name: args.projectName }),
          },
        },
      );
      const body = status === 200 ? (json as { id?: unknown; project_id?: unknown }) : null;
      return {
        status,
        message,
        id: typeof body?.id === 'string' ? body.id : null,
        projectId: typeof body?.project_id === 'string' ? body.project_id : null,
        workspaceFallback: workspaceFallback ?? null,
      };
    },

    /**
     * `POST /v1/private/datasets/delete` — delete a dataset by NAME, optionally
     * scoped to a project.
     *
     * The destructive half of the same lookup `retrieveDatasetByName` reads
     * through, and the highest-consequence line of opik#9659: the DAO's
     * `DELETE … WHERE workspace_id AND name` was replaced with a delete by the
     * resolved dataset's id, so a name held in two projects is refused (409)
     * instead of taking both. Returned rather than thrown on so one helper
     * serves the 204 and the 409.
     */
    async deleteDatasetByName(args: {
      datasetName: string;
      projectName?: string;
    }): Promise<RawApiResult> {
      const { status, message } = await rawFetch('POST', '/v1/private/datasets/delete', {
        body: {
          dataset_name: args.datasetName,
          ...(args.projectName === undefined ? {} : { project_name: args.projectName }),
        },
      });
      return { status, message, location: null };
    },

    /**
     * `GET /v1/private/datasets/{id}` reduced to its status — "does this dataset
     * still exist".
     *
     * `getDatasetSummary` throws on anything but 200, which is right for a
     * caller reading the summary and wrong for one asserting a delete landed:
     * 404 is the expected answer there, not an error. Mirrors
     * `automationRuleEvaluatorStatus`.
     */
    async datasetStatus(id: string): Promise<RawApiResult> {
      const { status, message } = await rawFetch('GET', `/v1/private/datasets/${id}`);
      return { status, message, location: null };
    },

    /**
     * `PUT /v1/private/datasets/items` addressed by dataset NAME rather than id —
     * the third endpoint that resolves a name, and the only one that CREATES the
     * dataset when the name resolves nowhere (`DatasetService.getOrCreate`).
     *
     * That combination is why it is worth driving: addressed with a project that
     * holds no such name, it falls back to the workspace-wide lookup, so the
     * same name living in two projects makes it ambiguous — and the answer to
     * "ambiguous" must be a refusal with nothing written, not a new dataset in
     * the project that was named.
     *
     * `writeDatasetItemsBatch` cannot express this: it addresses the dataset by
     * id, which is exactly the lookup being avoided. Item ids must be UUIDv7
     * (`uuid7()`), as there too.
     */
    async writeDatasetItemsByName(args: {
      datasetName: string;
      projectName?: string;
      items: Array<{ id: string; data: Record<string, unknown> }>;
    }): Promise<RawApiResult> {
      const { status, message } = await rawFetch('PUT', '/v1/private/datasets/items', {
        body: {
          dataset_name: args.datasetName,
          ...(args.projectName === undefined ? {} : { project_name: args.projectName }),
          items: args.items.map((item) => ({
            id: item.id,
            source: 'manual',
            data: item.data,
          })),
        },
      });
      return { status, message, location: null };
    },

    /**
     * The id `DELETE`/`GET /v1/private/prompts/{id}` expect. The Python SDK's
     * create_prompt returns the prompt VERSION id instead, which 404s against
     * both — so resolve by name rather than trusting the id it handed back.
     */
    async findPromptIdByName(name: string, projectId?: string): Promise<string | null> {
      // `name` is a partial-match search, so re-check it exactly.
      const page = await opik.api.prompts.getPrompts({
        name,
        size: 50,
        ...(projectId ? { projectId } : {}),
      });
      const match = (page.content ?? []).find((p) => p.name === name);
      return match?.id ? String(match.id) : null;
    },

    /**
     * Every library prompt in `projectId` named exactly `name`.
     *
     * A LIST and not a single prompt, because "how many are there" is half of
     * what the callers assert: a save that took the wrong branch creates a
     * SECOND prompt beside the one it should have committed to, and a lookup
     * that returned the first match would report that as a success.
     */
    async listPromptsByName(name: string, projectId?: string): Promise<LibraryPromptRef[]> {
      return localListPromptsByName(name, projectId);
    },

    /**
     * The one library prompt named `name`, asserting that it is the only one.
     *
     * Throws rather than returning null: every caller is about what a save
     * wrote, and "there are two prompts of this name now" is a failure of the
     * claim, not a missing precondition to branch on.
     */
    async getPromptByName(name: string, projectId?: string): Promise<LibraryPromptRef> {
      const matches = await localListPromptsByName(name, projectId);
      if (matches.length !== 1) {
        throw new Error(
          `getPromptByName("${name}") found ${matches.length} prompts, expected exactly 1`,
        );
      }
      return matches[0];
    },

    async promptExistsByName(name: string, projectId?: string): Promise<boolean> {
      const page = await opik.api.prompts.getPrompts({
        name,
        size: 50,
        ...(projectId ? { projectId } : {}),
      });
      return (page.content ?? []).some((p) => p.name === name);
    },

    async deletePrompt(id: string): Promise<void> {
      try {
        await opik.api.prompts.deletePrompt(id);
      } catch (err) {
        if (isNotFoundError(err)) return;
        throw err;
      }
    },

    /**
     * One `POST /v1/private/prompts/versions` — a new commit on `name`, or the
     * prompt itself when it does not exist yet.
     *
     * Returns the backend's own `versionNumber` rather than letting a caller
     * count creates: the label the prompt page renders comes from this field,
     * so a spec asserting on labels must compare against what the server said,
     * not against the order the fixture happened to write in.
     *
     * `metadata` is what decides how the front end READS the template back:
     * `parsePromptVersionContent` only parses it as structured message content
     * when the metadata says `{created_from: "opik_ui", type: "messages_json"}`,
     * and treats it as plain text otherwise. A seed that wants the structured
     * shape — a message with media parts, say — must send it.
     */
    async createPromptVersion(args: {
      name: string;
      template: string;
      projectId?: string;
      changeDescription?: string;
      metadata?: Record<string, unknown>;
      /**
       * `text` or `chat`, and only honoured on the call that CREATES the prompt
       * — the backend ignores it for a name that already exists and the
       * structure is immutable thereafter. It decides which of the Playground's
       * two library menus offers the prompt (the chat card's own loader filters
       * on it), so a chat seed must set it on its first version.
       */
      templateStructure?: 'text' | 'chat';
    }): Promise<PromptVersionRef> {
      const created = await opik.api.prompts.createPromptVersion({
        name: args.name,
        version: {
          template: args.template,
          ...(args.changeDescription ? { changeDescription: args.changeDescription } : {}),
          ...(args.metadata ? { metadata: args.metadata } : {}),
        },
        ...(args.templateStructure ? { templateStructure: args.templateStructure } : {}),
        ...(args.projectId ? { projectId: args.projectId } : {}),
      });
      const id = created.id;
      if (typeof id !== 'string' || id === '') {
        throw new Error(`createPromptVersion(${args.name}) returned no version id`);
      }
      return {
        id,
        promptId: created.promptId ? String(created.promptId) : '',
        // Absent, not defaulted: a version with no `version_number` is a mask
        // (or a backend that stopped sending the field), and either is a real
        // answer a label assertion must be able to see.
        versionNumber: created.versionNumber ?? null,
        commit: created.commit ?? null,
        template: created.template,
      };
    },

    /**
     * Every version of a prompt, newest first — the same ordering the prompt
     * page's version timeline requests.
     *
     * Paged through in full rather than read with one large `size`: the point
     * of the callers using this is prompts with more versions than one page
     * holds, which is exactly the case a single request would silently cut off.
     */
    async listPromptVersions(promptId: string): Promise<PromptVersionRef[]> {
      const content = await fetchAllPages(
        (page) =>
          opik.api.prompts.getPromptVersions(promptId, {
            page,
            size: 100,
            sorting: JSON.stringify([{ field: 'created_at', direction: 'DESC' }]),
          }),
        100,
      );
      return content.map((v) => ({
        id: String(v.id ?? ''),
        promptId: v.promptId ? String(v.promptId) : promptId,
        versionNumber: v.versionNumber ?? null,
        commit: v.commit ?? null,
        template: v.template,
      }));
    },

    /**
     * One commit, by version id — `GET /v1/private/prompts/versions/{id}`.
     *
     * Exists for the half of a prompt a version row cannot answer: `metadata`,
     * which is what tells the front end whether to read `template` as
     * structured message content or as plain text. `listPromptVersions` does
     * not carry it, and the shape a spec needs to compare against is the
     * stored template plus the metadata that gives it meaning.
     *
     * `template` and `metadata` are returned exactly as the server sent them,
     * including absent — a version whose template came back empty is a real
     * answer a caller may be asserting about, and defaulting it here would
     * erase the difference between "stored empty" and "not stored".
     */
    async getPromptVersion(
      versionId: string,
    ): Promise<{ id: string; template: string | undefined; metadata: unknown }> {
      const version = await opik.api.prompts.getPromptVersionById(versionId);
      return {
        id: String(version.id ?? ''),
        template: version.template,
        metadata: version.metadata,
      };
    },

    /**
     * One `PUT /v1/private/datasets/items` batch, with explicit control over
     * `batch_group_id` — the field that decides whether the write commits a new
     * dataset version (grouped: every batch sharing an id collapses into one)
     * or mutates the latest version in place (ungrouped, `batch_group_id`
     * omitted).
     *
     * Not reachable through the SDK bridge, which is why this exists alongside
     * `sdkClient.python.insertDatasetItems`. `Dataset.insert()` mints its own
     * batch_group_id per call, so the ungrouped mutate-latest path cannot be
     * driven through it at all; and it drops duplicate entries by content hash
     * before batching, so a batch carrying the same item id twice never reaches
     * the endpoint. Both are exactly what the version-counter specs seed.
     *
     * Item ids are caller-supplied and must be UUIDv7 (`uuid7()`) — the backend
     * rejects any other version, and the endpoint answers 204 with no body, so
     * a test asserting on which rows were stored has to mint them up front.
     */
    async writeDatasetItemsBatch(args: {
      datasetId: string;
      items: Array<{ id: string; data: Record<string, unknown> }>;
      /** Omit for the mutate-latest path; the backend reads null as "no group". */
      batchGroupId?: string;
    }): Promise<void> {
      await opik.api.datasets.createOrUpdateDatasetItems(
        {
          datasetId: args.datasetId,
          items: args.items.map((item) => ({
            id: item.id,
            source: 'manual' as const,
            data: item.data,
          })),
          ...(args.batchGroupId ? { batchGroupId: args.batchGroupId } : {}),
        },
        // The SDK retries a 429 itself, but on a 1s-doubling backoff: it reads
        // `Retry-After`, and Opik answers with `RateLimit-Reset`. Its default two
        // retries span ~3s of the 60s workspace window; six span ~63s. Safe for a
        // write, since the limiter refuses before the handler runs.
        { maxRetries: 6 },
      );
    },

    /**
     * `POST /v1/private/datasets/{id}/items/from-traces` — the write the
     * Add-to-dataset dialog makes, with `field_mappings` exposed.
     *
     * Through `rawFetch` rather than the pinned SDK for both of the usual
     * reasons at once. The pinned client predates `field_mappings`, so it
     * cannot express the field this exists to drive; and the endpoint's
     * validation half is a status plus a message ("unsupported field mappings:
     * …"), not a body, so a caller asserting a rejection needs both. The happy
     * path answers 204 with nothing in it — the item is read back through
     * `listDatasetItemsWithData`.
     *
     * The status is returned rather than thrown on so the same helper serves
     * the accept and the reject cases; callers assert `status` either way.
     */
    async createDatasetItemsFromTraces(args: {
      datasetId: string;
      traceIds: string[];
      enrichment: TraceEnrichmentOptions;
      /** Omitted entirely when absent — a null would not exercise the same branch. */
      fieldMappings?: Record<string, string>;
    }): Promise<RawApiResult> {
      const { status, message } = await rawFetch(
        'POST',
        `/v1/private/datasets/${args.datasetId}/items/from-traces`,
        {
          body: {
            trace_ids: args.traceIds,
            enrichment_options: {
              include_spans: args.enrichment.includeSpans,
              include_tags: args.enrichment.includeTags,
              include_feedback_scores: args.enrichment.includeFeedbackScores,
              include_comments: args.enrichment.includeComments,
              include_usage: args.enrichment.includeUsage,
              include_metadata: args.enrichment.includeMetadata,
            },
            ...(args.fieldMappings ? { field_mappings: args.fieldMappings } : {}),
          },
        },
      );
      return { status, message, location: null };
    },

    /** The `from-spans` sibling of `createDatasetItemsFromTraces`, same contract. */
    async createDatasetItemsFromSpans(args: {
      datasetId: string;
      spanIds: string[];
      enrichment: SpanEnrichmentOptions;
      fieldMappings?: Record<string, string>;
    }): Promise<RawApiResult> {
      const { status, message } = await rawFetch(
        'POST',
        `/v1/private/datasets/${args.datasetId}/items/from-spans`,
        {
          body: {
            span_ids: args.spanIds,
            enrichment_options: {
              include_tags: args.enrichment.includeTags,
              include_feedback_scores: args.enrichment.includeFeedbackScores,
              include_comments: args.enrichment.includeComments,
              include_usage: args.enrichment.includeUsage,
              include_metadata: args.enrichment.includeMetadata,
            },
            ...(args.fieldMappings ? { field_mappings: args.fieldMappings } : {}),
          },
        },
      );
      return { status, message, location: null };
    },

    /**
     * One page of `GET /v1/private/projects/{projectId}/datasets` with the
     * computed summary each row carries — the exact read the Datasets list
     * issues (`DatasetListPage.tsx` → `useProjectDatasetsList`).
     *
     * The project-scoped resource rather than `GET /v1/private/datasets?project_id=`:
     * both build the same `DatasetCriteria` and funnel into one
     * `DatasetService.find`, so the enrichment under test is shared — but only
     * one of them is the read the page makes, and a helper that claims to be
     * that read has to be it. `ProjectDatasetsResource` has its own param
     * plumbing and permission annotation, which the query-param resource does
     * not cover.
     *
     * Through `rawFetch` rather than the pinned SDK because the SDK's dataset
     * shape does not surface `latest_version`, and the summary is the whole
     * point of the read.
     *
     * `page`/`size` are exposed so a caller can prove the summary survives
     * pagination: the counts are zipped onto the page's rows, so a rewrite that
     * zips them in the wrong order is visible only when a page holds a subset.
     *
     * `total` comes back alongside the rows so a caller can assert the whole
     * project fitted in this single request: the enrichment mixes versioned and
     * fallback rows per response, so a spec about that mix is only asserting it
     * if every seeded dataset was on the one page.
     *
     * Counts are required rather than defaulted (see `toDatasetSummary`).
     * `dataset_items_count` is `@Nullable` in the API, and defaulting a missing
     * count to 0 would read as "an empty dataset" — indistinguishable from the
     * answer for a genuinely empty one, and so a count assertion that cannot
     * fail.
     */
    async listDatasetSummaries(args: {
      projectId: string;
      page?: number;
      size?: number;
    }): Promise<{ total: number; rows: DatasetSummaryRef[] }> {
      const query = new URLSearchParams({
        page: String(args.page ?? 1),
        size: String(args.size ?? 100),
      });
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/projects/${args.projectId}/datasets`,
        { query },
      );
      if (status !== 200) {
        throw new Error(
          `listDatasetSummaries: project ${args.projectId} answered ${status}: ${message}`,
        );
      }
      const page = json as { total?: number; content?: unknown[] };
      if (typeof page.total !== 'number') {
        throw new Error('listDatasetSummaries: response carried no `total`');
      }
      return {
        total: page.total,
        rows: (page.content ?? []).map(toDatasetSummary),
      };
    },

    /**
     * The same computed summary as it appears on one dataset's own detail read.
     *
     * The list and the detail are different code paths over the same four
     * lookups, so disagreeing is itself the bug: whichever of the two is wrong,
     * a user reading a number off the list and then opening the dataset sees
     * two different truths.
     */
    async getDatasetSummary(datasetId: string): Promise<DatasetSummaryRef> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/datasets/${datasetId}`,
      );
      if (status !== 200) {
        throw new Error(`getDatasetSummary: ${datasetId} answered ${status}: ${message}`);
      }
      return toDatasetSummary(json);
    },

    async getDatasetItems(datasetId: string): Promise<DatasetItemRef[]> {
      const page = await opik.api.datasets.getDatasetItems(datasetId);
      const content = page.content ?? [];
      return content.map((item) => ({
        id: String(item.id),
        data: (item.data ?? {}) as Record<string, unknown>,
      }));
    },

    /**
     * `GET /v1/private/experiments/{id}`'s `feedback_scores`, as name/value
     * pairs sorted by name.
     *
     * The aggregate the experiment header renders, and the collection that says
     * which scores were UPLOADED at all. That is the half a per-score read
     * cannot answer: a score the evaluation engine marked failed is not sent to
     * the backend, so its absence here — not merely a flag on the SDK's own
     * result — is what proves it never reached the feedback batch (opik#9396).
     *
     * The WHOLE collection, sorted, rather than a lookup by name: a caller
     * asserting "only this metric scored" needs the length pinned, and a
     * by-name read would pass over a build that had also uploaded the failed
     * ones under their own names.
     *
     * Through `rawFetch` because the value arrives as a decimal string on the
     * wire for some scores and a number for others; parsing it in one place
     * keeps every caller comparing numbers.
     */
    async experimentFeedbackScores(
      experimentId: string,
    ): Promise<Array<{ name: string; value: number }>> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/experiments/${experimentId}`,
      );
      if (status !== 200) {
        throw new Error(
          `experimentFeedbackScores(${experimentId}): answered ${status}: ${message}`,
        );
      }
      const scores = (json as { feedback_scores?: unknown } | null)?.feedback_scores;
      // An experiment with no scores answers `[]`, so a missing key means this
      // read is looking at something other than an experiment payload.
      if (!Array.isArray(scores)) {
        throw new Error(
          `experimentFeedbackScores(${experimentId}): 200 carried no feedback_scores array — ` +
            'cannot tell an experiment that scored nothing from a body this read cannot see.',
        );
      }
      return scores
        .map((raw) => {
          const score = raw as { name?: unknown; value?: unknown };
          return { name: String(score.name), value: Number(score.value) };
        })
        .sort((a, b) => a.name.localeCompare(b.name));
    },

    /**
     * The `execution_policy` of a suite's LATEST version — the exact read
     * `AddToTestSuiteDialog` makes (`useDatasetVersionsList`, page 1 size 1).
     *
     * The same page and size on purpose: the dialog's criteria come from
     * `content[0]`, so a spec asserting what the dialog should have shown has to
     * be looking at the same row. A different page size could legitimately
     * return a different version first and the two would disagree for reasons
     * that have nothing to do with the product.
     *
     * `null` when the version carries no policy, which is distinct from a
     * policy equal to the default — see `listSuiteItemPolicies`. Through
     * `rawFetch` because `execution_policy` is not on the pinned SDK's version
     * model.
     */
    async suiteVersionPolicy(datasetId: string): Promise<ExecutionPolicyRef | null> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/datasets/${datasetId}/versions`,
        { query: new URLSearchParams({ page: '1', size: '1' }) },
      );
      if (status !== 200) {
        throw new Error(`suiteVersionPolicy(${datasetId}): answered ${status}: ${message}`);
      }
      const content = (json as { content?: unknown } | null)?.content;
      if (!Array.isArray(content) || content.length === 0) {
        throw new Error(
          `suiteVersionPolicy(${datasetId}): 200 carried no versions — a suite always has at ` +
            'least one, so this read is looking in the wrong place rather than finding nothing.',
        );
      }
      const policy = (content[0] as { execution_policy?: unknown }).execution_policy;
      if (policy === null || policy === undefined) return null;
      const { runs_per_item: runs, pass_threshold: threshold } = policy as {
        runs_per_item?: unknown;
        pass_threshold?: unknown;
      };
      if (typeof runs !== 'number' || typeof threshold !== 'number') {
        throw new Error(
          `suiteVersionPolicy(${datasetId}): the latest version carries an execution_policy ` +
            `this read cannot decode: ${JSON.stringify(policy)}.`,
        );
      }
      return { runsPerItem: runs, passThreshold: threshold };
    },

    /**
     * Every item of a test suite with its own `execution_policy`, in the order
     * the items endpoint returns them.
     *
     * `null` means the item carries no policy of its own and so INHERITS the
     * suite's — which is a distinct state from holding a policy that happens to
     * equal the suite's, and the difference is the whole subject of opik#9482.
     * A caller must be able to tell them apart, so an absent policy is reported
     * as `null` rather than defaulted to anything.
     *
     * Through `rawFetch` because `execution_policy` is not on the pinned SDK's
     * dataset-item model at all: read through it, every item would report no
     * policy and an assertion that an override was stored could never fail.
     * An item whose policy is present but malformed throws rather than reading
     * as `null`, for the same reason.
     */
    async listSuiteItemPolicies(
      datasetId: string,
    ): Promise<Array<{ id: string; executionPolicy: ExecutionPolicyRef | null }>> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/datasets/${datasetId}/items`,
        { query: new URLSearchParams({ size: '500' }) },
      );
      if (status !== 200) {
        throw new Error(`listSuiteItemPolicies(${datasetId}): answered ${status}: ${message}`);
      }
      const content = (json as { content?: unknown } | null)?.content;
      if (!Array.isArray(content)) {
        throw new Error(
          `listSuiteItemPolicies(${datasetId}): 200 carried no content array — cannot tell ` +
            'a suite with no items from a read looking in the wrong place.',
        );
      }
      return content.map((raw) => {
        const item = raw as { id?: unknown; execution_policy?: unknown };
        const policy = item.execution_policy;
        if (policy === null || policy === undefined) {
          return { id: String(item.id), executionPolicy: null };
        }
        const { runs_per_item: runs, pass_threshold: threshold } = policy as {
          runs_per_item?: unknown;
          pass_threshold?: unknown;
        };
        if (typeof runs !== 'number' || typeof threshold !== 'number') {
          throw new Error(
            `listSuiteItemPolicies(${datasetId}): item ${String(item.id)} carries an ` +
              `execution_policy this read cannot decode: ${JSON.stringify(policy)}. ` +
              'Reporting it as "inherited" would make a stored override look like an absent one.',
          );
        }
        return { id: String(item.id), executionPolicy: { runsPerItem: runs, passThreshold: threshold } };
      });
    },

    /**
     * Versions of a dataset, newest first — the rows the Version history tab
     * renders, including the item counters it shows in "Item count".
     */
    async getDatasetVersions(datasetId: string): Promise<DatasetVersionRef[]> {
      const page = await opik.api.datasets.listDatasetVersions(datasetId, { size: 100 });
      const content = page.content ?? [];
      return content.map((v) => ({
        id: v.id ?? null,
        versionName: String(v.versionName ?? ''),
        versionHash: v.versionHash ?? null,
        itemsTotal: Number(v.itemsTotal ?? 0),
        itemsAdded: Number(v.itemsAdded ?? 0),
        itemsModified: Number(v.itemsModified ?? 0),
        itemsDeleted: Number(v.itemsDeleted ?? 0),
        isLatest: Boolean(v.isLatest),
        // `?? null`, not `?? ''`: see the field's doc comment.
        changeDescription: v.changeDescription ?? null,
      }));
    },

    /**
     * `POST /v1/private/datasets/{id}/items/changes` — the delta commit the
     * Records tab's "Save changes" makes, exposed for the one thing no other
     * seeding route can do: cut a new SUITE version whose assertions and
     * execution policy differ from the previous one's.
     *
     * The SDK's `create_test_suite` sets `global_assertions` and the policy
     * once, at creation, and `TestSuite.insert` carries whatever is already
     * there forward — so through the SDK alone every version of a suite has the
     * same policy. A spec checking that a version sheet shows the version's OWN
     * policy rather than the latest one cannot discriminate against a seed like
     * that: both answers look identical. This is what makes the two versions
     * differ.
     *
     * `baseVersion` is the previous version's row **id**, not its hash, and the
     * endpoint rejects a stale one with 409 rather than silently forking — so
     * the caller must pass the version that is latest right now.
     */
    async applyDatasetItemChanges(args: {
      datasetId: string;
      /** The current latest version's `id`. */
      baseVersionId: string;
      addedItems?: Array<{ id: string; data: Record<string, unknown> }>;
      deletedIds?: string[];
      changeDescription?: string;
      /** Version-level assertion names, packed into the llm_judge shape the FE reads. */
      assertionNames?: string[];
      executionPolicy?: ExecutionPolicyRef;
    }): Promise<void> {
      const { status, message } = await rawFetch(
        'POST',
        `/v1/private/datasets/${args.datasetId}/items/changes`,
        {
          body: {
            added_items: (args.addedItems ?? []).map((item) => ({
              id: item.id,
              source: 'manual',
              data: item.data,
            })),
            edited_items: [],
            deleted_ids: args.deletedIds ?? [],
            base_version: args.baseVersionId,
            ...(args.changeDescription ? { change_description: args.changeDescription } : {}),
            ...(args.assertionNames ? { evaluators: packLlmJudge(args.assertionNames) } : {}),
            ...(args.executionPolicy
              ? {
                  execution_policy: {
                    pass_threshold: args.executionPolicy.passThreshold,
                    runs_per_item: args.executionPolicy.runsPerItem,
                  },
                }
              : {}),
          },
        },
      );
      if (status !== 201) {
        throw new Error(
          `applyDatasetItemChanges(${args.datasetId}): expected 201, got ${status}: ${message}`,
        );
      }
    },

    /**
     * One version by its hash — `GET /v1/private/datasets/{id}/versions/hash/
     * {versionHash}`, the read the version-records sidebar makes when a row is
     * opened.
     *
     * Through `rawFetch` rather than the pinned SDK client, which predates the
     * endpoint. Throws on anything but a 200 rather than handing back a
     * nullable ref: every caller so far is asking what a version HOLDS, and a
     * null they would have to assert away first is just a way for a missing
     * version to arrive as a confusing comparison instead of as the failure it
     * is. A spec covering the endpoint's rejections — an unknown hash, or one
     * belonging to a different dataset — wants the status, and should take it
     * from a sibling built for that.
     */
    async getDatasetVersionByHash(args: {
      datasetId: string;
      versionHash: string;
    }): Promise<DatasetVersionDetailRef> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/datasets/${args.datasetId}/versions/hash/${args.versionHash}`,
      );
      if (status !== 200) {
        throw new Error(
          `getDatasetVersionByHash(${args.datasetId}, ${args.versionHash}): ` +
            `answered ${status}: ${message}`,
        );
      }
      const v = json as {
        id?: string;
        version_name?: string;
        version_hash?: string;
        items_total?: number;
        items_added?: number;
        items_modified?: number;
        items_deleted?: number;
        is_latest?: boolean;
        evaluators?: unknown;
        execution_policy?: unknown;
      };
      if (typeof v.version_hash !== 'string' || typeof v.version_name !== 'string') {
        throw new Error(
          `getDatasetVersionByHash(${args.versionHash}): 200 carried no version_hash/version_name`,
        );
      }
      return {
        id: String(v.id ?? ''),
        versionName: v.version_name,
        versionHash: v.version_hash,
        itemsTotal: Number(v.items_total ?? 0),
        itemsAdded: Number(v.items_added ?? 0),
        itemsModified: Number(v.items_modified ?? 0),
        itemsDeleted: Number(v.items_deleted ?? 0),
        isLatest: Boolean(v.is_latest),
        assertionNames: toAssertionNames(v.evaluators),
        executionPolicy: toExecutionPolicy(v.execution_policy),
      };
    },

    /**
     * Items as of one version — `GET /v1/private/datasets/{id}/items` with the
     * `version` query param the sidebar's table sends. Omit `versionHash` for
     * the unversioned read, which is what the live Records tab makes.
     *
     * One page, deliberately: the server's own `total` comes back alongside the
     * rows, so a caller can assert the whole answer — the count AND the
     * collection — rather than hunting its own rows inside it. A version read
     * that returned the right rows plus some it should have excluded is the
     * failure this exists to catch, and a paging loop would hide the count the
     * sidebar actually renders.
     *
     * `truncate: false` so item payloads come back whole; the markers a
     * version-scoping spec compares live in the data.
     */
    async listDatasetItemsAtVersion(args: {
      datasetId: string;
      /** Omitted entirely when absent — a null `version` is not the same request. */
      versionHash?: string;
      page?: number;
      size?: number;
    }): Promise<VersionedDatasetItemPage> {
      const query = new URLSearchParams({
        page: String(args.page ?? 1),
        size: String(args.size ?? 100),
        truncate: 'false',
        ...(args.versionHash ? { version: args.versionHash } : {}),
      });
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/datasets/${args.datasetId}/items`,
        { query },
      );
      if (status !== 200) {
        throw new Error(
          `listDatasetItemsAtVersion(${args.datasetId}, ${args.versionHash ?? 'latest'}): ` +
            `answered ${status}: ${message}`,
        );
      }
      const body = json as {
        total?: number;
        columns?: Array<{ name?: string }>;
        content?: Array<{
          id?: string;
          data?: Record<string, unknown>;
          description?: unknown;
          evaluators?: unknown;
          execution_policy?: unknown;
        }>;
      };
      if (typeof body.total !== 'number') {
        throw new Error('listDatasetItemsAtVersion: response carried no `total`');
      }
      return {
        total: body.total,
        // Sorted to match the sheet, whose data columns are sorted by name
        // before they become grid columns.
        columns: (body.columns ?? []).map((c) => String(c.name ?? '')).sort(),
        items: (body.content ?? []).map((item) => ({
          id: String(item.id ?? ''),
          data: item.data ?? {},
          assertionNames: toAssertionNames(item.evaluators),
          executionPolicy: toExecutionPolicy(item.execution_policy),
          // Typed check rather than `?? null`, so a non-string arriving here is
          // reported as "no description" rather than cast into one.
          description: typeof item.description === 'string' ? item.description : null,
        })),
      };
    },

    /**
     * Every item id actually stored in the dataset, paged out in full. This is
     * the ground truth a version's `items_total` is supposed to agree with, so
     * it must not be capped at a page — hence the loop. `truncate` drops the
     * item payloads we don't need, keeping a few-thousand-item read cheap.
     */
    async listDatasetItemIds(datasetId: string): Promise<string[]> {
      const pageSize = 1000;
      const ids: string[] = [];
      for (let page = 1; ; page++) {
        const result = await opik.api.datasets.getDatasetItems(datasetId, {
          page,
          size: pageSize,
          truncate: true,
        });
        const content = result.content ?? [];
        ids.push(...content.map((item) => String(item.id)));
        if (content.length < pageSize) return ids;
      }
    },

    /**
     * The same read as `listDatasetItemIds`, keeping each item's payload. The
     * sibling exists because `truncate: true` is what makes an id-only read of
     * a few thousand items cheap, and a caller comparing what was *stored*
     * against what was *sent* needs the payloads it drops. `getDatasetItems`
     * cannot stand in: it takes the endpoint's default page and so silently
     * answers for the first page alone.
     */
    async listDatasetItemsWithData(datasetId: string): Promise<DatasetItemRef[]> {
      const pageSize = 1000;
      const items: DatasetItemRef[] = [];
      for (let page = 1; ; page++) {
        const result = await opik.api.datasets.getDatasetItems(datasetId, {
          page,
          size: pageSize,
        });
        const content = result.content ?? [];
        items.push(
          ...content.map((item) => ({
            id: String(item.id),
            data: (item.data ?? {}) as Record<string, unknown>,
          })),
        );
        if (content.length < pageSize) return items;
      }
    },

    /**
     * The `columns` the dataset-items endpoint derives from what is stored —
     * the field list the Records grid builds its data columns from, and the one
     * the Add-to-dataset dialog's `useDatasetColumns` reads to decide which
     * rows to list under "Additional fields".
     *
     * Through `rawFetch` rather than the pinned SDK: the SDK's page shape drops
     * `columns` entirely, and the whole point of this read is the derived
     * column list rather than the rows. `size: 1` and `truncate` for the same
     * reason the FE hook sends them — the columns are a property of the version,
     * not of the page, so fetching payloads to learn them is waste.
     *
     * Sorted by name so a caller can compare the whole set: the endpoint's own
     * order is not specified, and a `find()` over it would pass just as well
     * against a response that also carried a column it should not have.
     */
    async listDatasetItemColumns(datasetId: string): Promise<DatasetItemColumnRef[]> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/datasets/${datasetId}/items`,
        { query: new URLSearchParams({ page: '1', size: '1', truncate: 'true' }) },
      );
      if (status !== 200) {
        throw new Error(`listDatasetItemColumns: ${datasetId} answered ${status}: ${message}`);
      }
      const columns = (json as { columns?: Array<{ name?: unknown; types?: unknown }> }).columns ?? [];
      return columns
        .map((column) => ({
          name: String(column.name ?? ''),
          types: Array.isArray(column.types) ? column.types.map(String) : [],
        }))
        .sort((a, b) => a.name.localeCompare(b.name));
    },

    /**
     * Dataset items under `filters`, with their tags — `GET /v1/private/datasets/
     * {id}/items`. This is the read the filter-scoped mutations preview: whatever
     * this returns is exactly the set a delete or batch-update with the same
     * filter is entitled to touch.
     */
    async listDatasetItemsFiltered(args: {
      datasetId: string;
      filters?: BackendFilter[];
    }): Promise<DatasetItemWithTagsRef[]> {
      const page = await opik.api.datasets.getDatasetItems(args.datasetId, {
        size: 1000,
        page: 1,
        ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
      });
      return (page.content ?? []).map((item) => ({
        id: String(item.id),
        data: (item.data ?? {}) as Record<string, unknown>,
        tags: (item as { tags?: string[] }).tags ?? [],
      }));
    },

    /**
     * Tag every dataset item matching `filters` — `PATCH /v1/private/datasets/
     * items/batch`. Scope is decided server-side by the filter, which is the
     * whole point: the caller never names the ids.
     */
    async batchUpdateDatasetItemsByFilter(args: {
      datasetId: string;
      filters: BackendFilter[];
      tags: string[];
    }): Promise<void> {
      await opik.api.datasets.batchUpdateDatasetItems({
        datasetId: args.datasetId,
        filters: args.filters as SdkDatasetItemFilters,
        update: { tagsToAdd: args.tags },
      });
    },

    /**
     * Delete every dataset item matching `filters` — `POST /v1/private/datasets/
     * items/delete`. Non-reversible and filter-scoped, so a test using it must
     * assert the surviving set exactly, not just that something was removed.
     *
     * **Ungrouped on purpose, and therefore not the UI's exact request.** No
     * `batch_group_id` is sent, so the backend mutates the latest dataset
     * version rather than creating a new one. The UI's select-all delete *does*
     * send one (`DatasetItemsActionsPanel` calls `generateBatchGroupId()` when
     * every row is selected), which commits the delete as its own version.
     *
     * The distinction is deliberate: what the filter-scoped endpoints needed
     * covering is *which rows a filter selects* — the destructive part, where an
     * over-matching filter silently deletes data. Version-commit semantics are a
     * separate contract, already asserted by `dataset-items.spec.ts` and
     * `dataset-version-counters.spec.ts` for the id-scoped paths. A caller that
     * wants the grouped behaviour must pass `batchGroupId` and assert the new
     * version; this helper does not, so do not read it as the user-facing path.
     */
    async deleteDatasetItemsByFilter(args: {
      datasetId: string;
      filters: BackendFilter[];
    }): Promise<void> {
      await opik.api.datasets.deleteDatasetItems({
        datasetId: args.datasetId,
        filters: args.filters as SdkDatasetItemFilters,
      });
    },

    /**
     * Delete named dataset items — `POST /v1/private/datasets/items/delete` in
     * its id-scoped form, the counterpart to `deleteDatasetItemsByFilter`.
     *
     * Grouped: a `batch_group_id` is always sent, so the delete commits as a new
     * dataset version rather than mutating the latest one in place. That is the
     * path the UI's row/bulk delete takes, and the one that moves a version's
     * `items_total` — which is what a caller asserting a rendered item count
     * after a delete is reading.
     */
    async deleteDatasetItemsByIds(itemIds: string[]): Promise<void> {
      if (itemIds.length === 0) return;
      await opik.api.datasets.deleteDatasetItems({
        itemIds,
        batchGroupId: crypto.randomUUID(),
      });
    },

    /**
     * The status and message a filter-scoped dataset-item mutation answers with,
     * without throwing — for the negative paths, where the contract is that a
     * filter the backend cannot serve is rejected at validation (400/422) rather
     * than blowing up in the query builder (500).
     *
     * `filters` is `unknown` on purpose: some of these cases send a filter list
     * that is deliberately malformed (a null element), which no typed filter
     * shape can express.
     */
    async datasetItemMutationStatus(args: {
      operation: 'delete' | 'batch-update';
      datasetId: string;
      filters: unknown;
    }): Promise<RawApiResult> {
      const { status, message } =
        args.operation === 'delete'
          ? await rawFetch('POST', '/v1/private/datasets/items/delete', {
              body: { dataset_id: args.datasetId, filters: args.filters },
            })
          : await rawFetch('PATCH', '/v1/private/datasets/items/batch', {
              body: {
                dataset_id: args.datasetId,
                filters: args.filters,
                update: { tags_to_add: ['should-never-be-applied'] },
              },
            });
      return { status, message };
    },

    /**
     * Dataset-item ids in the order the experiment-comparison grid asks for them
     * — `GET /v1/private/datasets/{id}/items/experiments/items?sorting=`.
     *
     * Ids only, and in order: this read exists to assert *which* rows come back
     * and in *what* order, never their content. The `sorting` field travels
     * verbatim, so `output.<key>` exercises the dynamic-key binding directly.
     */
    async listCompareItemIds(args: {
      datasetId: string;
      experimentIds: string[];
      sorting?: BackendSort[];
      size?: number;
    }): Promise<string[]> {
      const page = await opik.api.datasets.findDatasetItemsWithExperimentItems(args.datasetId, {
        experimentIds: JSON.stringify(args.experimentIds),
        size: args.size ?? 200,
        page: 1,
        truncate: true,
        ...(args.sorting?.length ? { sorting: JSON.stringify(args.sorting) } : {}),
      });
      return (page.content ?? []).map((item) => String(item.id));
    },

    /**
     * One page of the same read, with the envelope kept — the exact request the
     * comparison grid issues, and the one the browser export reissues over the
     * whole result set.
     *
     * `total` is part of the answer rather than a convenience: a seed that has
     * only half landed still returns a well-formed page, so a fixture that
     * waited on `ids.length` alone would open the browser against a partially
     * ingested comparison and assert on a row count that was never the seed's.
     * `filters`/`search`/`sorting` travel verbatim, so a caller can confirm a
     * scoped result set server-side before asking the UI to export it, and
     * `rows` carries each item's `data` so a caller can see what `truncate`
     * did to it — the difference between the grid's read and the export's.
     */
    async compareItemsPage(args: {
      datasetId: string;
      experimentIds: string[];
      page?: number;
      size?: number;
      search?: string;
      filters?: BackendFilter[];
      sorting?: BackendSort[];
      truncate?: boolean;
    }): Promise<{ total: number; ids: string[]; rows: DatasetItemRef[] }> {
      const page = await opik.api.datasets.findDatasetItemsWithExperimentItems(args.datasetId, {
        experimentIds: JSON.stringify(args.experimentIds),
        page: args.page ?? 1,
        size: args.size ?? 100,
        truncate: args.truncate ?? true,
        ...(args.search ? { search: args.search } : {}),
        ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
        ...(args.sorting?.length ? { sorting: JSON.stringify(args.sorting) } : {}),
      });
      if (typeof page.total !== 'number') {
        throw new Error(
          `compareItemsPage: dataset ${args.datasetId} answered without a total — ` +
            'cannot tell a fully ingested comparison from a partial one.',
        );
      }
      const content = page.content ?? [];
      return {
        total: page.total,
        ids: content.map((item) => String(item.id)),
        rows: content.map((item) => ({
          id: String(item.id),
          data: (item.data ?? {}) as Record<string, unknown>,
        })),
      };
    },

    /**
     * The same compare read, in the mode opik#9263 added: `experiment_ids`
     * OMITTED, so the server resolves the dataset's own experiments instead of
     * being told which ones to compare.
     *
     * A separate helper rather than an optional `experimentIds` on
     * `compareItemsPage`, and sent through `rawFetch` rather than the pinned
     * SDK client, for the same reason: the parameter has to be genuinely absent
     * from the query string. `findDatasetItemsWithExperimentItems` takes
     * `experimentIds` as a required argument, and an empty string or a `"[]"`
     * is NOT the same request — both are rejected 400 ("experiment_ids cannot
     * be empty"), which is the rejection a sibling here asserts. A helper that
     * could be called either way would make "omitted" one typo away from
     * "blank", and the two answers are different by design.
     *
     * `datasetVersions` travels as `dataset_versions`, the second parameter 9263
     * added: version hashes or the `latest` tag, scoping the resolution to
     * experiments run against one of those versions. It is only legal with
     * `experiment_ids` omitted, so it lives here and not on the supplied-ids
     * readers.
     *
     * **Sent as a JSON array under the PLURAL name.** 9263 shipped this as a
     * single `dataset_version` string; opik#9448 (OPIK-9113) generalised it to a
     * set when it added the experiment-item cursor stream, which takes the same
     * scope. The rename matters more than it looks: an unrecognised query
     * parameter is silently ignored rather than refused, so a caller still
     * sending the singular name gets an UNSCOPED read answering 200 — which
     * reads as "version scoping is broken" and, on a one-version dataset, as a
     * row set that happens to be right.
     *
     * Throws on anything but a 200. The validation and not-found paths are the
     * contract of `compareItemsReadStatus` below, which is built to report a
     * status rather than to be asserted against a row set.
     */
    async compareItemsAllExperiments(args: {
      datasetId: string;
      page?: number;
      size?: number;
      datasetVersions?: string[];
      /**
       * The SINGULAR, pre-opik#9448 spelling — `dataset_version=<hash>`, one
       * bare hash rather than a JSON array — sent instead of the plural one.
       *
       * Here so a spec can assert what a caller left on the old name actually
       * gets, which is the one thing no other helper can express: JAX-RS has no
       * `@QueryParam("dataset_version")` on this resource any more, so the
       * value is DISCARDED rather than refused and the read answers 200 with
       * every version's experiment items. That is not reachable through
       * `datasetVersions` (which sends the name the server knows) nor through
       * omitting it (which is an honestly unscoped read) — and the difference
       * between "I asked for v1 and got everything" and "I asked for nothing
       * and got everything" is invisible in the response body alone.
       *
       * Mutually exclusive with `datasetVersions` in practice; sending both
       * would be asserting about neither, so a caller picks one.
       */
      legacyDatasetVersion?: string;
    }): Promise<CompareExperimentSetRef> {
      const query = new URLSearchParams({
        page: String(args.page ?? 1),
        size: String(args.size ?? 100),
        truncate: 'true',
        ...(args.datasetVersions === undefined
          ? {}
          : { dataset_versions: JSON.stringify(args.datasetVersions) }),
        ...(args.legacyDatasetVersion === undefined
          ? {}
          : { dataset_version: args.legacyDatasetVersion }),
      });
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/datasets/${args.datasetId}/items/experiments/items`,
        { query },
      );
      if (status !== 200) {
        throw new Error(
          `compareItemsAllExperiments(${args.datasetId}` +
            `${args.datasetVersions === undefined ? '' : `, versions=${JSON.stringify(args.datasetVersions)}`}` +
            `${args.legacyDatasetVersion === undefined ? '' : `, dataset_version=${args.legacyDatasetVersion}`}) ` +
            `-> ${status}: ${message}`,
        );
      }
      const body = (json ?? {}) as {
        total?: unknown;
        content?: Array<Record<string, unknown>>;
      };
      if (typeof body.total !== 'number') {
        throw new Error(
          `compareItemsAllExperiments: dataset ${args.datasetId} answered without a total — ` +
            'cannot tell a fully ingested comparison from a partial one.',
        );
      }
      const content = body.content ?? [];
      const experimentIds: string[] = [];
      const experimentItemCounts: number[] = [];
      for (const item of content) {
        const items = (item.experiment_items ?? []) as Array<Record<string, unknown>>;
        experimentItemCounts.push(items.length);
        for (const ei of items) experimentIds.push(String(ei.experiment_id ?? ''));
      }
      return {
        total: body.total,
        ids: content.map((item) => String(item.id ?? '')),
        // De-duplicated, since the caller is asking which experiments the read
        // resolved, not how many rows each of them reached. Sorted so a
        // comparison against the seed's own list does not depend on the order
        // rows happened to come back in.
        experimentIds: [...new Set(experimentIds)].sort(),
        experimentItemCounts,
      };
    },

    /**
     * The status and message the compare read answers with, without throwing —
     * for opik#9263's validation and not-found paths.
     *
     * Every argument is a raw string (or deliberately absent) rather than a
     * typed value, because what is under test is precisely the shapes a typed
     * signature would make unrepresentable: `experiment_ids` present but BLANK,
     * `experiment_ids=[]`, a page size above the all-experiments cap, a
     * `dataset_versions` entry that no version carries, and `dataset_versions`
     * sent TOGETHER with `experiment_ids`. Each has its own message, and the
     * message is the contract — a 400 for the wrong reason is a different defect
     * from the one a caller is asserting.
     *
     * `datasetVersions` is the raw string that goes on the wire, not an array,
     * for the same reason the other arguments are raw: the blank and malformed
     * spellings are part of what this helper exists to send. See
     * `compareItemsAllExperiments` on the singular-to-plural rename.
     */
    async compareItemsReadStatus(args: {
      datasetId: string;
      /** Omitted entirely when absent — not sent as an empty value. */
      experimentIds?: string;
      datasetVersions?: string;
      page?: number;
      size?: number;
    }): Promise<RawApiResult> {
      const query = new URLSearchParams({
        page: String(args.page ?? 1),
        size: String(args.size ?? 100),
        truncate: 'true',
        ...(args.experimentIds === undefined ? {} : { experiment_ids: args.experimentIds }),
        ...(args.datasetVersions === undefined ? {} : { dataset_versions: args.datasetVersions }),
      });
      const { status, message } = await rawFetch(
        'GET',
        `/v1/private/datasets/${args.datasetId}/items/experiments/items`,
        { query },
      );
      return { status, message };
    },

    /**
     * `POST /v1/private/datasets/items/experiments/items/stream` — the
     * cursor-paged experiment-item read opik#9588 (OPIK-9047) added, and the
     * path the Python SDK's `find_experiment_items_for_dataset` takes when
     * `experiment_ids` is omitted.
     *
     * A different endpoint from the all-experiments `GET` above, not a streaming
     * flavour of it: that one is offset-paged, capped at 100 rows and returns
     * one row per DATASET ITEM carrying a result per experiment, while this one
     * is keyset-paged, capped at 2,000 and returns one row per EXPERIMENT ITEM.
     * They also disagree about what a page is, which is why the two have
     * separate readers rather than a shared one with a flag.
     *
     * The dataset is named in the BODY, not in the path — the path carries no
     * `{id}` segment at all — which is what makes the `dataset_name` form
     * expressible and is why every rejection below is a body-validation 422
     * rather than a routing 404.
     *
     * Written by hand rather than through `rawFetch`, for the reason
     * `searchSpanIds` is: the endpoint answers `application/octet-stream` as
     * one JSON object per line, so `JSON.parse` over the whole body fails and
     * `rawFetch` would hand the raw NDJSON back as an error "message".
     *
     * A line that carries no `id` is thrown rather than skipped. The streamer
     * really does emit its error object mid-stream, and swallowing it would
     * turn a truncated answer into a SHORT PAGE — which is precisely the signal
     * a cursor-paging caller reads as "this was the last page", so a dropped
     * tail would present as a complete read that silently lost rows.
     *
     * Returns the status and the body's own error message instead of throwing on
     * a non-200, so the 404 (unknown dataset or version) and the 422 validation
     * shapes are assertable; `rows` is empty in that case rather than partial.
     */
    async streamDatasetExperimentItems(args: {
      /** Omitted from the body entirely when absent, so `dataset_name` can be the identifier. */
      datasetId?: string;
      datasetName?: string;
      projectName?: string;
      limit?: number;
      lastRetrievedId?: string;
      lastRetrievedExperimentId?: string;
      datasetVersions?: string[];
      filters?: string;
    }): Promise<RawApiResult & { rows: DatasetExperimentItemStreamRowRef[] }> {
      const headers: Record<string, string> = {
        Accept: 'application/octet-stream',
        'Content-Type': 'application/json',
        'Comet-Workspace': env.workspace,
      };
      const key = apiKey ?? env.apiKey;
      if (key) headers['Authorization'] = key;

      // Draining a dataset by cursor is by definition a burst of reads against
      // one workspace, the same shape `searchSpanIds` backs off for.
      const { status, text } = await withRateLimitRetry(async () => {
        const res = await fetch(
          `${env.apiBaseUrl}/v1/private/datasets/items/experiments/items/stream`,
          {
            method: 'POST',
            headers,
            body: JSON.stringify({
              ...(args.datasetId === undefined ? {} : { dataset_id: args.datasetId }),
              ...(args.datasetName === undefined ? {} : { dataset_name: args.datasetName }),
              ...(args.projectName === undefined ? {} : { project_name: args.projectName }),
              ...(args.limit === undefined ? {} : { limit: args.limit }),
              ...(args.lastRetrievedId === undefined
                ? {}
                : { last_retrieved_id: args.lastRetrievedId }),
              ...(args.lastRetrievedExperimentId === undefined
                ? {}
                : { last_retrieved_experiment_id: args.lastRetrievedExperimentId }),
              ...(args.datasetVersions === undefined
                ? {}
                : { dataset_versions: args.datasetVersions }),
              ...(args.filters === undefined ? {} : { filters: args.filters }),
              truncate: true,
            }),
          },
        );
        const body = await res.text();
        if (res.status === 429) {
          // Thrown so `withRateLimitRetry` can see it; every other status is a
          // value the caller asserts on.
          throw Object.assign(new Error(`stream experiment items -> 429`), { statusCode: 429 });
        }
        return { status: res.status, text: body };
      });

      if (status !== 200) {
        let message = text;
        try {
          const m = (JSON.parse(text) as { message?: unknown } | null)?.message;
          if (typeof m === 'string') message = m;
        } catch {
          // Not JSON — keep the raw text, as `rawFetch` does.
        }
        return { status, message, rows: [] };
      }

      const rows: DatasetExperimentItemStreamRowRef[] = [];
      for (const line of text.split('\n')) {
        const trimmed = line.trim();
        if (!trimmed) continue;
        const parsed = JSON.parse(trimmed) as {
          id?: unknown;
          experiment_id?: unknown;
          dataset_item_id?: unknown;
        };
        if (
          typeof parsed.id !== 'string' ||
          typeof parsed.experiment_id !== 'string' ||
          typeof parsed.dataset_item_id !== 'string'
        ) {
          throw new Error(
            'streamDatasetExperimentItems: the stream emitted a line that is not a placeable ' +
              `experiment item (it must carry id, experiment_id and dataset_item_id): ${trimmed.slice(0, 300)}`,
          );
        }
        rows.push({
          id: parsed.id,
          experimentId: parsed.experiment_id,
          datasetItemId: parsed.dataset_item_id,
        });
      }
      return { status, message: '', rows };
    },

    /**
     * The compare read projected to each row's TRACE-SOURCED fields.
     *
     * `compareItemsPage` keeps the dataset item's `data` and
     * `compareItemsPairedPage` keeps the row → trace pairing; neither carries
     * `input`, `output`, `duration` or `total_estimated_cost`, which come from
     * the trace rather than from the dataset item and are precisely what the
     * read's project pruning can silently blank.
     *
     * That pruning is the reason this projection exists. The compare query
     * narrows `traces` / `spans` / `comments` to a set of target projects, and
     * a project missing from that set does not error — it drops the trace's
     * data and leaves an otherwise well-formed row with empty cells. Only a
     * read that can see these fields can tell that apart from a healthy
     * response.
     *
     * `truncate: false`, unlike the two readers above: truncation shortens
     * string values, and a caller here is comparing an output against what it
     * seeded.
     *
     * `traceMetadata` rides here alongside `input` and `output` because
     * opik#9402 late-materializes all THREE of them in one join per page — so a
     * mis-join that paired a row with another row's payloads moves them
     * together, and a projection that could only see two of the three would
     * leave the one a user most often spots the discrepancy in unasserted.
     */
    async compareItemsTraceData(args: {
      datasetId: string;
      experimentIds: string[];
      page?: number;
      size?: number;
    }): Promise<{
      total: number;
      rows: Array<{
        id: string;
        data: Record<string, unknown>;
        experimentItems: Array<{
          experimentId: string;
          traceId: string;
          input: unknown;
          output: unknown;
          traceMetadata: unknown;
          duration: number | null;
          totalEstimatedCost: number | null;
        }>;
      }>;
    }> {
      const query = new URLSearchParams({
        experiment_ids: JSON.stringify(args.experimentIds),
        page: String(args.page ?? 1),
        size: String(args.size ?? 100),
        truncate: 'false',
      });
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/datasets/${args.datasetId}/items/experiments/items`,
        { query },
      );
      if (status !== 200) {
        throw new Error(
          `GET compare items (dataset ${args.datasetId}) -> ${status}: ${message}`,
        );
      }
      const body = (json ?? {}) as {
        total?: unknown;
        content?: Array<Record<string, unknown>>;
      };
      if (typeof body.total !== 'number') {
        throw new Error(
          `compareItemsTraceData: dataset ${args.datasetId} answered without a total — ` +
            'cannot tell a fully ingested comparison from a partial one.',
        );
      }
      return {
        total: body.total,
        rows: (body.content ?? []).map((item) => ({
          id: String(item.id ?? ''),
          // The dataset item's own `data`, so a caller can pair the row's
          // identity against the payloads below without a second read — which
          // is the whole question when the two are joined separately.
          data: (item.data ?? {}) as Record<string, unknown>,
          experimentItems: ((item.experiment_items ?? []) as Array<Record<string, unknown>>).map(
            (ei) => ({
              experimentId: String(ei.experiment_id ?? ''),
              traceId: String(ei.trace_id ?? ''),
              // Left as the server sent them, `null` for absent: "the field
              // came back empty" is the answer under test, and any default
              // here would hide it.
              input: ei.input ?? null,
              output: ei.output ?? null,
              traceMetadata: ei.trace_metadata ?? null,
              duration: typeof ei.duration === 'number' ? ei.duration : null,
              totalEstimatedCost:
                typeof ei.total_estimated_cost === 'number' ? ei.total_estimated_cost : null,
            }),
          ),
        })),
      };
    },

    /**
     * The same page again, projected to the row → trace pairing instead of to
     * `data`.
     *
     * Exists because completeness and uniqueness are both blind to a
     * permutation: a read that handed row N the trace seeded for row M still
     * returns every id exactly once, with the right total, on the right number
     * of pages. The join between a dataset item and the trace its experiment
     * item names is what a paged assembly can scramble, and nothing else the
     * client exposes can see it.
     *
     * `page` and `size` are required, unlike on `compareItemsPage`: the callers
     * here are walking a population deliberately, and a defaulted page size
     * would silently read something other than the one under test — which for
     * this endpoint is the whole point, since the shipped default (2,000) is the
     * value the estate has never paged at.
     *
     * `truncate: true` matches what the grid asks for. Safe for this projection:
     * truncation shortens long string values inside `data`, and `idx` is a small
     * number, so the field this reads back is the field the seed wrote.
     */
    async compareItemsPairedPage(args: {
      datasetId: string;
      experimentIds: string[];
      page: number;
      size: number;
    }): Promise<{ total: number; rows: ComparePairedRowRef[] }> {
      const page = await opik.api.datasets.findDatasetItemsWithExperimentItems(args.datasetId, {
        experimentIds: JSON.stringify(args.experimentIds),
        page: args.page,
        size: args.size,
        truncate: true,
      });
      if (typeof page.total !== 'number') {
        throw new Error(
          `compareItemsPairedPage: dataset ${args.datasetId} answered without a total — ` +
            'cannot tell a fully ingested comparison from a partial one.',
        );
      }
      return {
        total: page.total,
        rows: (page.content ?? []).map((item) => {
          const idx = (item.data as Record<string, unknown> | undefined)?.idx;
          return {
            id: String(item.id),
            idx: typeof idx === 'number' ? idx : null,
            experimentItems: (item.experimentItems ?? []).map((ei) => ({
              experimentId: String(ei.experimentId),
              traceId: String(ei.traceId),
            })),
          };
        }),
      };
    },

    /**
     * `GET /v1/private/datasets/{id}/items/experiments/items/stats` — the
     * column statistics the compare grid renders in its own headers, for the
     * same `filters` the grid's row read carries.
     *
     * A sibling of `compareItemsPage` rather than part of it, because the two
     * are separate requests over separate queries that are allowed to
     * disagree — and disagreeing is the defect opik#9618 fixed, where the
     * stats query's filters sat in an INNER JOIN `ON` instead of a `WHERE`. A
     * helper that returned both from one call could not express "the rows
     * answered and the statistics did not".
     *
     * Raw fetch, and the status returned rather than thrown on, for the two
     * usual reasons together: the pinned SDK has no binding for this path, and
     * a stats call that answers 500 under one filter shape and 200 under
     * another is precisely what a caller here is asserting — so the status is
     * part of the answer, not an error to raise.
     *
     * `stats` is kept as the server's own `{name, type, value}` triples
     * (`ProjectStatRef`), unflattened. A `Record<string, number>` would be
     * easier to read and would lose two things a caller needs: `duration`
     * arrives as a `{p50, p90, p99}` object rather than a scalar, and a stat
     * being ABSENT (no `feedback_scores.<name>` under an `is empty` filter) is
     * a different answer from one present and zero.
     */
    async compareItemsStats(args: {
      datasetId: string;
      experimentIds: string[];
      filters?: BackendFilter[];
    }): Promise<{ status: number; message: string; stats: ProjectStatRef[] }> {
      const query = new URLSearchParams({
        experiment_ids: JSON.stringify(args.experimentIds),
        ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
      });
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/datasets/${args.datasetId}/items/experiments/items/stats`,
        { query },
      );
      if (status !== 200) return { status, message, stats: [] };

      const body = (json ?? {}) as { stats?: unknown };
      if (!Array.isArray(body.stats)) {
        throw new Error(
          `compareItemsStats: dataset ${args.datasetId} answered 200 without a \`stats\` array — ` +
            `got ${JSON.stringify(body).slice(0, 200)}. An empty statistics row and a malformed ` +
            'answer are different findings and must not read alike.',
        );
      }
      return {
        status,
        message,
        stats: body.stats.map((stat) => {
          const item = (stat ?? {}) as { name?: unknown; type?: unknown; value?: unknown };
          if (typeof item.name !== 'string' || item.name === '') {
            throw new Error(
              `compareItemsStats: a stat arrived with no name: ${JSON.stringify(stat)}`,
            );
          }
          return { name: item.name, type: String(item.type), value: item.value };
        }),
      };
    },

    /**
     * `POST /v1/private/workspaces/metrics/spans` — the aggregation a dashboard
     * Time series widget plots when it is scoped to "All projects in the
     * workspace". Raw fetch because the pinned SDK has no binding for it, and
     * because the widget's own payload (including a 400) is what's under test.
     *
     * `projectIds` is deliberately absent from the body when empty: that is how
     * the front end asks for the whole workspace, and a specific project would
     * route the widget to `/projects/{id}/metrics` instead — a different
     * endpoint entirely.
     */
    async workspaceSpanMetric(args: {
      metricType: WorkspaceMetricType;
      interval: MetricInterval;
      intervalStart: Date;
      intervalEnd: Date;
      /** Sent verbatim: these tests assert on the exact payload the UI emits. */
      filters?: unknown[];
    }): Promise<RawApiResult & { series: MetricSeries[] }> {
      const { status, message, json } = await rawFetch(
        'POST',
        '/v1/private/workspaces/metrics/spans',
        {
          body: {
            metric_type: args.metricType,
            interval: args.interval,
            interval_start: args.intervalStart.toISOString(),
            interval_end: args.intervalEnd.toISOString(),
            ...(args.filters?.length ? { filters: args.filters } : {}),
          },
        },
      );
      return { status, message, series: toMetricSeries(json) };
    },

    /**
     * `POST /v1/private/projects/{id}/metrics` — the aggregation a Time series
     * widget plots when it is scoped to one project rather than to the whole
     * workspace. A different endpoint from `workspaceSpanMetric` above, and the
     * only one that renders the per-metric-type project predicate OPIK-7725
     * gated, so the two are not interchangeable.
     *
     * Raw fetch for the same two reasons as the workspace read: the pinned SDK
     * has no binding for it, and the status is part of the contract under test
     * — a mis-gated bind surfaces as 500, not as a wrong number.
     *
     * `intervalEnd` is OPTIONAL, and omitting it is not the same request with a
     * default filled in. Every date-range preset that ends today sends no
     * `interval_end` at all (`calculateIntervalStartAndEnd` returns undefined
     * for one), and on that branch the read has no upper id bound: a row whose
     * UUIDv7 id instant is in the future counts, clamped into the latest
     * bucket. A caller that passed `new Date()` instead would be driving the
     * other branch and could never observe it.
     */
    async projectMetric(args: {
      projectId: string;
      metricType: ProjectMetricType;
      interval: MetricInterval;
      intervalStart: Date;
      intervalEnd?: Date;
      breakdown?: MetricBreakdown;
    }): Promise<RawApiResult & { series: MetricSeries[] }> {
      const { status, message, json } = await rawFetch(
        'POST',
        `/v1/private/projects/${args.projectId}/metrics`,
        {
          body: {
            metric_type: args.metricType,
            interval: args.interval,
            interval_start: args.intervalStart.toISOString(),
            ...(args.intervalEnd ? { interval_end: args.intervalEnd.toISOString() } : {}),
            ...(args.breakdown
              ? {
                  breakdown: {
                    field: args.breakdown.field,
                    ...(args.breakdown.subMetric === undefined
                      ? {}
                      : { sub_metric: args.breakdown.subMetric }),
                    ...(args.breakdown.metadataKey === undefined
                      ? {}
                      : { metadata_key: args.breakdown.metadataKey }),
                  },
                }
              : {}),
          },
        },
      );
      return { status, message, series: toMetricSeries(json) };
    },

    /**
     * Uploads one attachment against a trace or span through the real
     * presigned multipart flow: `upload-start` → PUT the bytes → `upload-complete`.
     *
     * `mimeType` is optional *and meant to be omitted*: with no caller-supplied
     * type the backend falls through to `tika.detect(fileName)`, which is the
     * only reachable surface of the tika dependency and the thing the
     * attachments spec asserts on.
     *
     * When it IS supplied it goes on BOTH requests, which is not belt-and-braces.
     * `AttachmentService` calls `getMimeType` twice over two different payloads:
     * on `upload-start` the answer only reaches S3's `CreateMultipartUpload`,
     * while the type actually STORED on the attachment row comes from the
     * `upload-complete` request (`AttachmentService.java:171`). Sending it on
     * start alone gets it silently discarded and tika re-derives from the file
     * name — which turns a mime-type test into a no-op that passes for the wrong
     * reason, because a name like `photo.PNG` resolves to `image/png` anyway.
     *
     * Deployment-neutral. On S3 `upload-start` hands back a genuine presigned
     * URL, which must be PUT to with no `Authorization` header — adding one
     * breaks the signature. On MinIO (the OSS compose stack) it hands back a URL
     * on this same API instead, which *does* need the workspace headers. Hence
     * the origin check rather than a hard-coded choice of one or the other.
     */
    async uploadAttachment(args: {
      projectName: string;
      entityType: 'trace' | 'span';
      entityId: string;
      fileName: string;
      /** A Buffer, not a bare Uint8Array: `fetch` will not take a shared-buffer view. */
      content: Buffer<ArrayBuffer>;
      mimeType?: string;
    }): Promise<void> {
      const start = await rawFetch('POST', '/v1/private/attachment/upload-start', {
        body: {
          file_name: args.fileName,
          num_of_file_parts: 1,
          project_name: args.projectName,
          entity_type: args.entityType,
          entity_id: args.entityId,
          path: attachmentBasePath(),
          ...(args.mimeType === undefined ? {} : { mime_type: args.mimeType }),
        },
      });
      if (start.status !== 200) {
        throw new Error(
          `POST /v1/private/attachment/upload-start (${args.fileName}) -> ${start.status}: ${start.message}`,
        );
      }
      const { upload_id: uploadId, pre_sign_urls: preSignUrls } = start.json as {
        upload_id?: string;
        pre_sign_urls?: string[];
      };
      const url = preSignUrls?.[0];
      if (!uploadId || !url) {
        throw new Error(
          `upload-start (${args.fileName}) returned no upload_id/pre_sign_urls: ${JSON.stringify(start.json)}`,
        );
      }

      const put = await fetch(url, {
        method: 'PUT',
        headers: url.startsWith(env.apiBaseUrl) ? workspaceHeaders() : {},
        body: args.content,
      });
      if (!put.ok) {
        throw new Error(
          `PUT attachment part (${args.fileName}) -> ${put.status}: ${(await put.text()).slice(0, 300)}`,
        );
      }
      // MinIO's stand-in upload answers 204 with no ETag; S3 always sends one.
      const eTag = put.headers.get('etag') ?? 'BEMinIO';

      const complete = await rawFetch('POST', '/v1/private/attachment/upload-complete', {
        body: {
          file_name: args.fileName,
          project_name: args.projectName,
          entity_type: args.entityType,
          entity_id: args.entityId,
          file_size: args.content.byteLength,
          upload_id: uploadId,
          uploaded_file_parts: [{ e_tag: eTag, part_number: 1 }],
          // The request the stored mime type is read from — see the note above.
          ...(args.mimeType === undefined ? {} : { mime_type: args.mimeType }),
        },
      });
      if (complete.status !== 204 && complete.status !== 200) {
        throw new Error(
          `POST /v1/private/attachment/upload-complete (${args.fileName}) -> ${complete.status}: ${complete.message}`,
        );
      }
    },

    /**
     * `GET /v1/private/attachment/list` for one entity.
     *
     * `path` must be the base64url of the API base URL; a raw URL answers
     * `400 Invalid base URL format`.
     */
    async listAttachments(args: {
      projectId: string;
      entityType: 'trace' | 'span';
      entityId: string;
    }): Promise<AttachmentRef[]> {
      const query = new URLSearchParams({
        project_id: args.projectId,
        entity_type: args.entityType,
        entity_id: args.entityId,
        path: attachmentBasePath(),
        size: '100',
        page: '1',
      });
      const { status, message, json } = await rawFetch(
        'GET',
        '/v1/private/attachment/list',
        { query },
      );
      if (status !== 200) {
        throw new Error(`GET /v1/private/attachment/list -> ${status}: ${message}`);
      }
      const content =
        (json as { content?: Array<Record<string, unknown>> } | null)?.content ?? [];
      return content.map((a) => {
        const mimeType = a.mime_type;
        if (typeof mimeType !== 'string' || mimeType === '') {
          throw new Error(
            `attachment '${String(a.file_name)}' came back with no mime_type: ${JSON.stringify(a)}`,
          );
        }
        return {
          fileName: String(a.file_name ?? ''),
          mimeType,
          fileSize: Number(a.file_size ?? 0),
          link: typeof a.link === 'string' ? a.link : null,
        };
      });
    },

    /**
     * `POST /v1/private/attachment/delete`. Deleting the owning trace cascades
     * to its attachments, but a fixture that seeds attachments onto a trace it
     * does not own has to clean up its own objects.
     */
    async deleteAttachments(args: {
      projectId: string;
      entityType: 'trace' | 'span';
      entityId: string;
      fileNames: string[];
    }): Promise<void> {
      if (args.fileNames.length === 0) return;
      const { status, message } = await rawFetch('POST', '/v1/private/attachment/delete', {
        body: {
          file_names: args.fileNames,
          entity_type: args.entityType,
          entity_id: args.entityId,
          container_id: args.projectId,
        },
      });
      if (status !== 204 && status !== 200 && status !== 404) {
        throw new Error(`POST /v1/private/attachment/delete -> ${status}: ${message}`);
      }
    },

    /**
     * Stats for the projects whose name matches `name`, optionally scoped to a
     * time window — the exact call the v2 Projects table makes to fill its
     * "(30d)" columns.
     *
     * Raw fetch rather than `opik.api.projects.getProjectStats`: the pinned TS
     * SDK's request type has no from_time/to_time, and the window is the whole
     * point here. Switch to the typed call once the SDK exposes them.
     */
    async getProjectStats(args: {
      name: string;
      fromTime?: Date;
      toTime?: Date;
    }): Promise<ProjectStatsRef[]> {
      const params = new URLSearchParams({ name: args.name, size: '100' });
      if (args.fromTime) params.set('from_time', args.fromTime.toISOString());
      if (args.toTime) params.set('to_time', args.toTime.toISOString());

      const headers: Record<string, string> = {
        Accept: 'application/json',
        'Comet-Workspace': env.workspace,
      };
      const key = apiKey ?? env.apiKey;
      if (key) headers['Authorization'] = key;

      const res = await fetch(`${env.apiBaseUrl}/v1/private/projects/stats?${params}`, {
        headers,
      });
      if (!res.ok) {
        throw new Error(
          `GET /v1/private/projects/stats -> ${res.status}: ${(await res.text()).slice(0, 300)}`,
        );
      }
      const body = (await res.json()) as {
        content?: Array<{
          project_id?: string;
          trace_count?: number | null;
          thread_count?: number | null;
          error_count?: { count?: number | null } | null;
          feedback_scores?: Array<{ name: string; value: number }> | null;
        }>;
      };
      return (body.content ?? []).map((item) => ({
        projectId: String(item.project_id ?? ''),
        // Outside every seeded window the backend answers 200 with the metrics
        // absent rather than zeroed, so null and 0 are genuinely different
        // answers here and must not be collapsed.
        traceCount: item.trace_count ?? null,
        threadCount: item.thread_count ?? null,
        errorCount: item.error_count?.count ?? null,
        feedbackScores: Object.fromEntries(
          (item.feedback_scores ?? []).map((s) => [s.name, Number(s.value)]),
        ),
      }));
    },

    /**
     * `POST /v1/private/projects/{id}/kpi-cards` — the four numbers the Logs
     * page renders above its table, for the current period and the equal-length
     * period immediately before it.
     *
     * Raw fetch because the pinned SDK has no binding for it, and because the
     * status is part of what a caller asserts: an unservable entity type is a
     * 400, not a wrong number.
     *
     * `filters` is sent verbatim when given. The Logs page always sends a
     * `source = sdk` filter; a caller seeding into a fresh project through the
     * SDK/REST writes gets the same answer either way, and says so rather than
     * copying the front end's payload for its own sake.
     */
    async projectKpiCards(args: {
      projectId: string;
      entityType: 'traces' | 'spans' | 'threads';
      intervalStart: Date;
      intervalEnd?: Date;
      filters?: unknown[];
    }): Promise<RawApiResult & { stats: KpiCardStat[] }> {
      const { status, message, json } = await rawFetch(
        'POST',
        `/v1/private/projects/${args.projectId}/kpi-cards`,
        {
          body: {
            entity_type: args.entityType,
            interval_start: args.intervalStart.toISOString(),
            ...(args.intervalEnd ? { interval_end: args.intervalEnd.toISOString() } : {}),
            ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
          },
        },
      );
      const body = json as {
        stats?: Array<{
          type?: string;
          current_value?: number | null;
          previous_value?: number | null;
        }>;
      } | null;
      return {
        status,
        message,
        stats: (body?.stats ?? []).map((stat) => ({
          type: stat.type as KpiCardStat['type'],
          // `?? null`, never `?? 0`: the response declares these always-present
          // but nullable, and a zeroed absent card would read as a real value.
          currentValue: stat.current_value ?? null,
          previousValue: stat.previous_value ?? null,
        })),
      };
    },

    /**
     * `GET /v1/private/projects/{id}/activities` — the read behind the project
     * home page's "Recent activity" list.
     *
     * The whole envelope, items verbatim: the list merges six sources in one
     * response, so a caller asserting on one of them has to be able to see
     * that the others did not also change. `total` comes back for the same
     * reason the other paged reads return it — an item silently dropped from
     * `content` is otherwise indistinguishable from one that was never there.
     *
     * `name` is a plain string even for `trace_daily`, where it carries a
     * COUNT (`RecentActivityService.toTraceDailyItem` stringifies it). Left as
     * the server spells it rather than parsed to a number here: the front end
     * renders the string, so a spec comparing the page against this read is
     * comparing like with like, and a count that came back as `"3.0"` or
     * `"3 traces"` fails instead of being normalised into agreement.
     *
     * Through `rawFetch` because the pinned SDK has no recent-activity surface
     * at all.
     */
    async listRecentActivity(args: {
      projectId: string;
      page?: number;
      size?: number;
    }): Promise<RecentActivityPageRef> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/projects/${args.projectId}/activities`,
        {
          query: new URLSearchParams({
            page: String(args.page ?? 1),
            size: String(args.size ?? 10),
          }),
        },
      );
      if (status !== 200) {
        throw new Error(
          `listRecentActivity(project ${args.projectId}): expected 200, got ${status}: ${message}`,
        );
      }
      const body = (json ?? {}) as {
        total?: number;
        content?: Array<Record<string, unknown>>;
      };
      if (typeof body.total !== 'number') {
        throw new Error(
          `listRecentActivity(project ${args.projectId}): 200 response carried no numeric ` +
            "'total' — the envelope is where a dropped item shows up, so it cannot be assumed.",
        );
      }
      return {
        total: body.total,
        items: (body.content ?? []).map((item) => {
          // Asserted, not defaulted: an item with no type or no name is a
          // malformed response, and coercing it to '' would turn that into an
          // item the caller simply filters out.
          if (typeof item.type !== 'string' || typeof item.name !== 'string') {
            throw new Error(
              `listRecentActivity(project ${args.projectId}): an activity item arrived ` +
                `without a string type/name: ${JSON.stringify(item)}`,
            );
          }
          return {
            type: item.type,
            name: item.name,
            id: String(item.id ?? ''),
            createdAt: String(item.created_at ?? ''),
          };
        }),
      };
    },

    /**
     * `GET /v1/private/toggles/` — the feature-toggle map the front end reads
     * on boot, so a spec can tell "this deployment does not offer the surface"
     * from "the surface is broken".
     *
     * Needed because a toggled-off surface does not fail visibly: a route
     * behind one redirects to its fallback, and a spec that then waits for the
     * gated page's own heading times out with no hint that the feature was
     * simply off. `project_homepage_enabled` is the live example — it defaults
     * to `false`, so `/projects/{id}/home` replaces itself with `/logs`.
     *
     * Returns `false` for a key the deployment does not report at all, which is
     * the same answer the front end's own `DEFAULT_STATE` merge gives an older
     * backend: absent means not offered.
     */
    async isFeatureToggleEnabled(key: string): Promise<boolean> {
      const { status, message, json } = await rawFetch('GET', '/v1/private/toggles/');
      if (status !== 200) {
        throw new Error(`isFeatureToggleEnabled(${key}): expected 200, got ${status}: ${message}`);
      }
      const toggles = (json ?? {}) as Record<string, unknown>;
      return toggles[key] === true;
    },

    /**
     * By id, unlike findExperimentByName — `findExperiments({ name })` is not
     * scoped to a project, so a same-named experiment elsewhere would answer
     * for this one.
     */
    async experimentExists(id: string): Promise<boolean> {
      try {
        await opik.api.experiments.getExperimentById(id);
        return true;
      } catch (err) {
        if (isNotFoundError(err)) return false;
        throw err;
      }
    },

    async findExperimentByName(name: string): Promise<ExperimentRefDetail | null> {
      const page = await opik.api.experiments.findExperiments({ name, size: 50 });
      const content = page.content ?? [];
      const match = content.find((e) => e.name === name);
      if (!match) return null;
      return {
        id: String(match.id),
        name: match.name as string,
        datasetId: match.datasetId ? String(match.datasetId) : null,
        projectId: match.projectId ? String(match.projectId) : null,
      };
    },

    async listExperimentsWithPrefix(prefix: string): Promise<ExperimentRefDetail[]> {
      const page = await opik.api.experiments.findExperiments({ name: prefix, size: 500 });
      const content = page.content ?? [];
      return content
        .filter((e) => typeof e.name === 'string' && (e.name as string).startsWith(prefix))
        .map((e) => ({
          id: String(e.id),
          name: e.name as string,
          datasetId: e.datasetId ? String(e.datasetId) : null,
          projectId: e.projectId ? String(e.projectId) : null,
        }));
    },

    /**
     * Every experiment recorded against one dataset, scoped by the server.
     *
     * The narrowing is the point. `listExperimentsWithPrefix('')` turns the
     * server-side name filter off and then filters client-side, so it can only
     * ever see the first 500 rows the workspace happens to return — fine for a
     * real prefix, but a closed-set assertion built on it ("this dataset holds
     * exactly these two experiments") silently becomes a truncation test on a
     * shared environment that already holds more. A dataset seeded by a fixture
     * holds a handful, so scoping the query keeps the set genuinely closed.
     */
    async listExperimentsForDataset(datasetId: string): Promise<ExperimentRefDetail[]> {
      const page = await opik.api.experiments.findExperiments({ datasetId, size: 500 });
      return (page.content ?? []).map((e) => ({
        id: String(e.id),
        name: e.name as string,
        datasetId: e.datasetId ? String(e.datasetId) : null,
        projectId: e.projectId ? String(e.projectId) : null,
      }));
    },

    /**
     * `GET /v1/private/experiments` under a `filters` payload, reporting the
     * status and message rather than throwing on them.
     *
     * Its own method rather than an option on `listExperimentsForDataset`,
     * which goes through the pinned SDK: that client has no `filters`
     * parameter, and what opik#9456 added is a new filterable FIELD, so the two
     * failure classes the repo's own filter checklist names are both HTTP
     * answers rather than row sets — a missing `FIELD_TYPE_VALIDATION_MAP`
     * entry is a 500 from an NPE, and a missing operator entry is a 400. A
     * helper that threw on either could not tell them apart from each other, or
     * from a read that simply returned nothing.
     *
     * `datasetId` travels as the endpoint's own camelCase `datasetId` param
     * (every sibling on this resource is snake_case; this one is not), and it
     * is required: the workspace is shared, so an unscoped read is a
     * truncation test rather than a closed set.
     *
     * `total` and `ids` are both carried for the reason the compare readers
     * give — a filter that leaked rows can move either one without the other —
     * and `ids` is left in server order, since ordering is not what a filter
     * assertion is about.
     */
    async listExperimentsFiltered(args: {
      datasetId: string;
      filters?: BackendFilter[];
      page?: number;
      size?: number;
    }): Promise<RawApiResult & { total: number | null; ids: string[] }> {
      const query = new URLSearchParams({
        datasetId: args.datasetId,
        page: String(args.page ?? 1),
        size: String(args.size ?? 100),
        ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
      });
      const { status, message, location, json } = await rawFetch(
        'GET',
        '/v1/private/experiments',
        { query },
      );
      if (status !== 200) return { status, message, location, total: null, ids: [] };
      const body = (json ?? {}) as { total?: unknown; content?: Array<{ id?: unknown }> };
      if (typeof body.total !== 'number') {
        throw new Error(
          `listExperimentsFiltered: dataset ${args.datasetId} answered 200 without a total — ` +
            'cannot tell a filtered population from a partial read.',
        );
      }
      return {
        status,
        message,
        location,
        total: body.total,
        ids: (body.content ?? []).map((e) => String(e.id ?? '')),
      };
    },

    /**
     * `GET /v1/private/experiments?project_id=…` — the read behind the project
     * Experiments page, optionally narrowed by the `evaluation_method` filter
     * its Test suites / Datasets tabs send.
     *
     * Raw rather than through the pinned SDK's `findExperiments`, for two
     * reasons that both matter to a tab assertion. The projection drops
     * `evaluation_method` and `dataset_version_summary` entirely, which are the
     * two fields the tabs are made of; and `filters` is a JSON-encoded query
     * param the generated client has no binding for, so the tab's own
     * server-side narrowing could not be reproduced at all.
     *
     * `evaluationMethod` takes an operator as well as a value because the two
     * tabs do not mirror each other: Test suites sends `= evaluation_suite`
     * while Datasets sends `!= evaluation_suite`, so that a legacy experiment
     * stored under any other method still shows somewhere. Hard-coding `=` here
     * would make the Datasets half of a partition assertion test a query the
     * page never sends.
     */
    async listExperimentsForProject(args: {
      projectId: string;
      evaluationMethod?: { operator: '=' | '!='; value: string };
      /** Deliberately explicit: a membership assertion must not inherit a page size. */
      size?: number;
    }): Promise<ProjectExperimentPage> {
      const query = new URLSearchParams({
        project_id: args.projectId,
        size: String(args.size ?? 100),
      });
      if (args.evaluationMethod) {
        query.set(
          'filters',
          JSON.stringify([
            {
              id: 'evaluation_method',
              field: 'evaluation_method',
              type: 'string',
              operator: args.evaluationMethod.operator,
              value: args.evaluationMethod.value,
            },
          ]),
        );
      }
      const { status, message, json } = await rawFetch('GET', '/v1/private/experiments', { query });
      if (status !== 200) {
        throw new Error(
          `listExperimentsForProject(${args.projectId}): expected 200, got ${status}: ${message}`,
        );
      }
      const body = (json ?? {}) as {
        total?: unknown;
        content?: Array<Record<string, unknown>>;
      };
      if (typeof body.total !== 'number') {
        throw new Error(
          `listExperimentsForProject(${args.projectId}): the answer carried no numeric 'total' — ` +
            'cannot assert a closed set against a page of unknown completeness',
        );
      }
      const content = Array.isArray(body.content) ? body.content : [];
      return {
        total: body.total,
        experiments: content.map((row) => {
          const summary = row.dataset_version_summary as { version_name?: unknown } | null;
          return {
            id: String(row.id),
            name: String(row.name),
            evaluationMethod:
              typeof row.evaluation_method === 'string' ? row.evaluation_method : null,
            datasetId: typeof row.dataset_id === 'string' ? row.dataset_id : null,
            datasetVersionName:
              typeof summary?.version_name === 'string' ? summary.version_name : null,
          };
        }),
      };
    },

    /**
     * `GET /v1/private/projects/{projectId}/experiments` under the prompt
     * filter — the read behind the prompt detail page's Experiments tab.
     *
     * A third experiments reader beside `listExperimentsForDataset` and
     * `listExperimentsForProject`, because the tab's own read is neither of
     * them and a spec about what that tab LISTS has to reach what the tab
     * reaches. Two things make it its own address:
     *
     *  - The endpoint is the PROJECT-scoped one (`/projects/{id}/experiments`),
     *    not `/experiments?project_id=`. `useExperimentsList` switches to it
     *    the moment a `projectId` is given, and the prompt tab always gives
     *    one.
     *  - The prompt is not a parameter at all. `generatePromptFilters` sends it
     *    as a FILTER — `prompt_ids contains <promptId>` — so reproducing the
     *    tab's population means reproducing that filter, which no typed SDK
     *    call offers. It is the prompt's id here, never a version id, even
     *    though the link table stores versions.
     *
     * `datasetId` adds the tab's own Item source narrowing as a second filter,
     * conjoined exactly as the filter bar conjoins it, so one call can answer
     * both "what does the tab list" and "what does the tab list once filtered".
     *
     * `total` and `ids` both travel, for the reason the compare readers give: a
     * filter that leaked rows can move either without the other. `ids` is left
     * in server order, since ordering is not what a filter assertion is about.
     */
    async listExperimentsForPrompt(args: {
      projectId: string;
      promptId: string;
      /** The Item source filter the tab's own bar sends, when narrowing. */
      datasetId?: string;
      /** Deliberately explicit: a closed-set assertion must not inherit a page size. */
      size?: number;
    }): Promise<{ total: number; ids: string[] }> {
      const filters: BackendFilter[] = [
        {
          field: 'prompt_ids',
          type: 'string',
          operator: 'contains',
          value: args.promptId,
        },
      ];
      if (args.datasetId !== undefined) {
        filters.push({
          field: 'dataset_id',
          type: 'string',
          operator: '=',
          value: args.datasetId,
        });
      }
      const query = new URLSearchParams({
        size: String(args.size ?? 100),
        filters: JSON.stringify(filters),
      });
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/projects/${args.projectId}/experiments`,
        { query },
      );
      if (status !== 200) {
        throw new Error(
          `listExperimentsForPrompt(${args.promptId}): expected 200, got ${status}: ${message}`,
        );
      }
      const body = (json ?? {}) as { total?: unknown; content?: Array<{ id?: unknown }> };
      if (typeof body.total !== 'number') {
        throw new Error(
          `listExperimentsForPrompt(${args.promptId}): the answer carried no numeric 'total' — ` +
            'cannot assert a closed set against a page of unknown completeness',
        );
      }
      return {
        total: body.total,
        ids: (body.content ?? []).map((row) => String(row.id ?? '')),
      };
    },

    /**
     * The `evaluation_method` one experiment reads back as.
     *
     * Read, never assumed, by any spec about the filter opik#9456 added: an
     * experiment created without the field is stored on the enum's default, and
     * a spec that hard-coded a guess at which value that is would assert its
     * own assumption. Returns the string verbatim, `null` only when the key is
     * genuinely absent — collapsing an absent method into `'dataset'` is what
     * would let a filter that matched nothing look like one that matched the
     * default.
     */
    async getExperimentEvaluationMethod(id: string): Promise<string | null> {
      const { status, message, json } = await rawFetch('GET', `/v1/private/experiments/${id}`);
      if (status !== 200) {
        throw new Error(`getExperimentEvaluationMethod: ${id} answered ${status}: ${message}`);
      }
      const method = (json as { evaluation_method?: unknown } | null)?.evaluation_method;
      if (method === undefined || method === null) return null;
      return String(method);
    },

    /**
     * The EXPERIMENT feedback score names a project has, sorted.
     *
     * A third endpoint over a third table, beside the trace and thread readers
     * below: it is the one behind the per-score columns the Experiments table
     * offers (`useExperimentsFeedbackScoresNames`). Reading it is what makes an
     * assertion about those columns a claim about the tab rather than about the
     * project's data — a score that this endpoint never reported could not have
     * produced a column either way, so a picker missing it would pass.
     */
    async listExperimentFeedbackScoreNames(projectId: string): Promise<string[]> {
      return feedbackScoreNames('/v1/private/experiments/feedback-scores/names', projectId);
    },

    async deleteExperiment(id: string): Promise<void> {
      try {
        await opik.api.experiments.deleteExperimentsById({ ids: [id] });
      } catch (err) {
        if (isNotFoundError(err)) return;
        throw err;
      }
    },

    /**
     * One experiment by id, as the server stored it.
     *
     * `findExperimentByName` cannot answer "what name did this experiment end
     * up with", which is the question a naming test asks: it looks the row up
     * BY the name, so an experiment that was stored under a different name than
     * the one requested simply reads as absent, and the failure says "not
     * found" instead of naming the two strings that disagree.
     */
    async getExperiment(id: string): Promise<ExperimentRefDetail> {
      const experiment = await opik.api.experiments.getExperimentById(id);
      const name = experiment.name;
      // Asserted, not defaulted: the generated client types `name` as optional,
      // and a `?? ''` here would turn "the server dropped the name" — the exact
      // regression this exists to catch — into a comparison against an empty
      // string that reads like an ordinary mismatch.
      if (typeof name !== 'string') {
        throw new Error(`getExperiment: experiment ${id} carried no name`);
      }
      return {
        id: String(experiment.id),
        name,
        datasetId: experiment.datasetId ? String(experiment.datasetId) : null,
        projectId: experiment.projectId ? String(experiment.projectId) : null,
      };
    },

    /**
     * One experiment's pass rate as the server computed it — `pass_rate`,
     * `passed_count` and `total_count` on `GET /v1/private/experiments/{id}`.
     *
     * Raw rather than through the pinned SDK, which projects none of the three.
     * This is the number the compare header's badge renders, and reading it is
     * what makes a badge assertion a claim about the FORMATTING rather than
     * about the arithmetic: a badge reading "99%" over a server that stored
     * 0.98 is a different defect from one that rounded 0.995 up, and only the
     * pair separates them.
     *
     * All three are required rather than defaulted. A `?? 0` here would turn
     * "the server reported no pass rate" into a comparison against zero, which
     * is itself a legitimate pass rate — so the absence has to fail loudly or a
     * spec could go green having verified nothing. An experiment that genuinely
     * has none (the `dataset` method) is not this reader's subject; callers that
     * need to tell "no pass rate" from "a pass rate of zero" read the group
     * aggregations, which omit the keys entirely.
     */
    async getExperimentPassRate(id: string): Promise<{
      passRate: number;
      passedCount: number;
      totalCount: number;
    }> {
      const { status, message, json } = await rawFetch('GET', `/v1/private/experiments/${id}`);
      if (status !== 200) {
        throw new Error(`getExperimentPassRate: ${id} answered ${status}: ${message}`);
      }
      const body = (json ?? {}) as Record<string, unknown>;
      const read = (key: string): number => {
        const value = body[key];
        if (typeof value !== 'number') {
          throw new Error(
            `getExperimentPassRate: experiment ${id} answered 200 with no numeric '${key}' ` +
              `(got ${JSON.stringify(value)}) — a missing pass rate must not read as zero`,
          );
        }
        return value;
      };
      return {
        passRate: read('pass_rate'),
        passedCount: read('passed_count'),
        totalCount: read('total_count'),
      };
    },

    /**
     * The experiment's AGGREGATED feedback scores — `feedback_scores` on
     * `GET /v1/private/experiments/{id}`, a `List<FeedbackScoreAverage>` the
     * backend computes as the mean per score name across the run's items.
     *
     * Raw rather than through the pinned SDK because the subject is the average
     * the server computed, and these are the numbers the Experiments table's
     * score columns render. Not derivable from the per-item scores a caller
     * already has: those come from the SDK's own `evaluate()` return, so
     * comparing them to each other would never leave the client — this is the
     * read that says the scores were STORED under the right names.
     *
     * Flattened to name -> value, and the array is required rather than
     * defaulted to `[]`: an experiment that aggregated nothing is the failure a
     * caller is here to catch, and an empty map compares equal to "no scores
     * were expected" in every assertion that follows. Throws rather than
     * asserting so this module stays free of test-runner imports.
     */
    async getExperimentFeedbackScores(id: string): Promise<Record<string, number>> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/experiments/${id}`,
      );
      if (status !== 200) {
        throw new Error(
          `getExperimentFeedbackScores: experiment ${id} read answered ${status}: ${message}`,
        );
      }
      const scores = (json as { feedback_scores?: unknown } | null)?.feedback_scores;
      if (!Array.isArray(scores)) {
        throw new Error(
          `getExperimentFeedbackScores: experiment ${id} carried no feedback_scores array ` +
            `(got ${scores === undefined ? 'nothing' : typeof scores})`,
        );
      }
      return Object.fromEntries(
        scores.map((entry) => {
          const score = (entry ?? {}) as { name?: unknown; value?: unknown };
          if (typeof score.name !== 'string' || score.name === '') {
            throw new Error(
              `getExperimentFeedbackScores: experiment ${id} carried a nameless score: ${JSON.stringify(entry)}`,
            );
          }
          const value = Number(score.value);
          if (!Number.isFinite(value)) {
            throw new Error(
              `getExperimentFeedbackScores: score '${score.name}' on experiment ${id} is not ` +
                `a finite number (got ${JSON.stringify(score.value)})`,
            );
          }
          return [score.name, value];
        }),
      );
    },

    /**
     * The same read as `getExperimentFeedbackScores`, for a caller whose
     * subject IS an experiment with no scores: `null` when the payload carried
     * no `feedback_scores` array at all.
     *
     * A separate method rather than an option, because the two contracts are
     * opposite and both are right for their callers. `getExperimentFeedbackScores`
     * throws on an absent array on purpose — nearly every caller has just run an
     * `evaluate()` and "nothing aggregated" is the failure it is there to catch,
     * which an empty map would silently pass. A caller seeding a DELIBERATELY
     * unscored experiment needs the absence reported rather than thrown, and
     * reaching for the strict helper there is what makes the seed's own proof
     * fail as a fixture error.
     *
     * `null` and `{}` are kept apart for the reason the group aggregates are:
     * the server omitting the array and the server reporting an empty one are
     * different answers, and a spec asserting "this experiment has no score"
     * should say which one it saw.
     */
    async getExperimentFeedbackScoresOrNone(
      id: string,
    ): Promise<Record<string, number> | null> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/experiments/${id}`,
      );
      if (status !== 200) {
        throw new Error(
          `getExperimentFeedbackScoresOrNone: experiment ${id} read answered ${status}: ${message}`,
        );
      }
      const scores = (json as { feedback_scores?: unknown } | null)?.feedback_scores;
      return (
        toScoreAverages(scores, `GET /v1/private/experiments/${id}`) ?? null
      );
    },

    /**
     * `GET /v1/private/experiments/{id}`'s `metadata`, exactly as the wire
     * carried it.
     *
     * Raw rather than through the pinned SDK because the contract under test is
     * what the run STORED, key for key: the Playground writes its config there
     * (`metadata.messages` is the authored prompt template, as a JSON string),
     * and the compare Configuration tab is a view over the same object. A
     * camel-cased projection would rename a user's own metadata keys.
     *
     * Throws rather than answering `{}` when the key is absent: an experiment
     * that lost its metadata is the failure a caller is here to catch, and an
     * empty object compares equal to "nothing was stored" in every assertion
     * that follows.
     */
    async getExperimentMetadata(id: string): Promise<Record<string, unknown>> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/experiments/${id}`,
      );
      if (status !== 200) {
        throw new Error(`getExperimentMetadata: experiment ${id} read answered ${status}: ${message}`);
      }
      const metadata = (json as { metadata?: unknown } | null)?.metadata;
      if (metadata === null || typeof metadata !== 'object' || Array.isArray(metadata)) {
        throw new Error(
          `getExperimentMetadata: experiment ${id} carried no metadata object (got ${
            Array.isArray(metadata) ? 'an array' : typeof metadata
          })`,
        );
      }
      return metadata as Record<string, unknown>;
    },

    /**
     * `GET /v1/private/experiments/{id}`'s `prompt_versions`, exactly as the
     * wire carried them.
     *
     * Raw rather than through the pinned SDK because the contract under test is
     * the difference between an ABSENT key and a null one. The frontend decides
     * a linked prompt has been deleted with `isUndefined(prompt_name)`, so a
     * backend that started sending `prompt_name: null` would silently turn the
     * deleted tag into an enabled link with an empty label — and the SDK's
     * camel-cased, optional-typed projection cannot tell the two apart. The
     * backend omits nulls today (`JsonInclude.Include.NON_NULL`), which is
     * exactly the assumption worth pinning.
     *
     * `null` rather than `[]` when the key is missing altogether: an experiment
     * that lost its links and one that never had any are different answers.
     */
    async getExperimentPromptVersionsRaw(
      id: string,
    ): Promise<RawApiResult & { promptVersions: Record<string, unknown>[] | null }> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/experiments/${id}`,
      );
      const raw = (json as { prompt_versions?: unknown } | null)?.prompt_versions;
      return {
        status,
        message,
        promptVersions: Array.isArray(raw) ? (raw as Record<string, unknown>[]) : null,
      };
    },

    /**
     * The two fields of an experiment that decide how the compare route renders
     * it, read off the raw response.
     *
     * Neither is on `ExperimentRefDetail`, and neither is incidental:
     * `evaluation_method` selects the Items tab's sidebar
     * (`isTestSuiteExperiment`), and `project_id` is what both sidebars hand to
     * `useExperimentItemMedia` as the project to look attachments up under. A
     * fixture that seeds for either needs to prove they actually landed —
     * missing, both fail silently, as a panel that renders with no media rather
     * than as an error.
     *
     * `null` for absent rather than a default: "the server did not send one" is
     * exactly the state a caller here is checking for.
     */
    async getExperimentRenderFields(
      id: string,
    ): Promise<{ evaluationMethod: string | null; projectId: string | null }> {
      const { status, message, json } = await rawFetch('GET', `/v1/private/experiments/${id}`);
      if (status !== 200) {
        throw new Error(`GET /v1/private/experiments/${id} -> ${status}: ${message}`);
      }
      const body = (json ?? {}) as { evaluation_method?: unknown; project_id?: unknown };
      return {
        evaluationMethod:
          typeof body.evaluation_method === 'string' ? body.evaluation_method : null,
        projectId: typeof body.project_id === 'string' ? body.project_id : null,
      };
    },

    /**
     * `POST /v1/private/experiments/execute` — the write path a test-suite run
     * takes, and the one that carries a per-variant `experiment_name`
     * (OPIK-3268). The pinned SDK has no binding for it, so this goes through
     * `rawFetch` like the other contract-level calls above.
     *
     * Returns rather than throws on a non-2xx: the endpoint's rejection of a
     * blank name is behaviour under test.
     *
     * `versionHash` and `datasetVersionId` are the pair the Playground sends
     * (`useRunExperimentExecution`), and both are omitted rather than nulled
     * when absent so a caller testing the unversioned payload exercises the
     * shape the page actually posts. The hash is the load-bearing one: the
     * backend streams the dataset's items AT that version, so it is what decides
     * whether `requireDatasetItems` sees any — and therefore the only way to ask
     * this endpoint about one version of a dataset rather than its latest.
     */
    async executeExperiments(args: {
      datasetName: string;
      datasetId: string;
      projectName: string;
      prompts: ExecutePromptSeed[];
      versionHash?: string;
      datasetVersionId?: string;
    }): Promise<ExecuteExperimentsResult> {
      const { status, message, json } = await rawFetch('POST', '/v1/private/experiments/execute', {
        body: {
          dataset_name: args.datasetName,
          dataset_id: args.datasetId,
          project_name: args.projectName,
          ...(args.versionHash === undefined ? {} : { version_hash: args.versionHash }),
          ...(args.datasetVersionId === undefined
            ? {}
            : { dataset_version_id: args.datasetVersionId }),
          prompts: args.prompts.map((prompt) => ({
            model: prompt.model,
            messages: prompt.messages,
            ...(prompt.experimentName === undefined
              ? {}
              : { experiment_name: prompt.experimentName }),
          })),
        },
      });

      const body = json as {
        experiments?: Array<{ experiment_id?: string; prompt_index?: number }>;
        total_items?: number;
        errors?: string[];
      } | null;

      // The validation failures answer `{"errors": [...]}` rather than the
      // `message` field `rawFetch` prefers, so fold them in — otherwise a
      // caller asserting on the rejection text gets the raw JSON blob.
      const errors = body?.errors;
      const detail = Array.isArray(errors) && errors.length > 0 ? errors.join('; ') : message;

      return {
        status,
        message: detail,
        experiments: (body?.experiments ?? [])
          .map((entry) => {
            // Validated rather than coerced. `String(undefined)` is the string
            // `"undefined"` and `Number(undefined)` is `NaN`, and both survive
            // as far as the caller: the first registers a teardown id that
            // deletes nothing, the second sorts arbitrarily and silently
            // scrambles the prompt-to-experiment mapping this whole call
            // exists to establish. Fail where the bad field is.
            if (typeof entry.experiment_id !== 'string' || entry.experiment_id === '') {
              throw new Error(
                `executeExperiments: response entry carried no experiment_id: ${JSON.stringify(entry)}`,
              );
            }
            if (!Number.isInteger(entry.prompt_index)) {
              throw new Error(
                `executeExperiments: response entry carried a non-integer prompt_index: ${JSON.stringify(entry)}`,
              );
            }
            return {
              experimentId: entry.experiment_id,
              promptIndex: entry.prompt_index as number,
            };
          })
          .sort((a, b) => a.promptIndex - b.promptIndex),
        totalItems: typeof body?.total_items === 'number' ? body.total_items : null,
      };
    },

    /**
     * `PUT /v1/private/assertion-results` — the batch a test-suite run's judge
     * writes, with the verdicts chosen rather than judged.
     *
     * The only way to put a suite experiment on a KNOWN pass rate. See
     * `AssertionResultSeed`.
     *
     * One request, not chunked: the endpoint caps a batch at 1000 and a seed
     * that silently became two writes is no longer atomic, which is the worst
     * possible input to a spec whose subject is an aggregate over all of them.
     */
    async writeAssertionResults(args: {
      projectName: string;
      results: AssertionResultSeed[];
    }): Promise<void> {
      if (args.results.length < 1 || args.results.length > 1000) {
        throw new Error(
          `writeAssertionResults: the endpoint accepts 1..1000 results, got ${args.results.length}`,
        );
      }
      const blank = args.results.find((result) => result.name === '');
      if (blank) {
        throw new Error(
          `writeAssertionResults: trace ${blank.traceId} was given a blank assertion name — ` +
            "the pass-rate query counts assertions with `name != ''`, so such a row is invisible " +
            'to the very aggregate a caller writes these for',
        );
      }
      await postSeedWrite(
        '/v1/private/assertion-results',
        `writeAssertionResults of ${args.results.length} into '${args.projectName}'`,
        {
          entity_type: 'trace',
          assertion_results: args.results.map((result) => ({
            entity_id: result.traceId,
            project_name: args.projectName,
            name: result.name,
            status: result.status,
            // `sdk` is what a real `opik.run_tests` run writes, and the
            // pass-rate query does not filter on source — so this keeps the
            // seeded rows indistinguishable from judged ones rather than
            // exercising a path no run takes.
            source: 'sdk',
          })),
        },
        204,
        'PUT',
      );
    },

    /**
     * `GET /v1/private/experiments/groups/aggregations` — the read behind every
     * aggregated cell on an Experiments group row.
     *
     * Keyed in the answer by the grouped value, so under the default item-source
     * grouping the key is the dataset id. `types` mirrors what the frontend
     * sends (`["regular"]`), so what a spec reads here is the same population
     * the page renders rather than a superset that happened to agree.
     */
    async experimentGroupAggregations(args: {
      projectId: string;
      groupBy?: ExperimentGroupBy[];
      types?: string[];
    }): Promise<Record<string, ExperimentGroupAggregationRef>> {
      const query = new URLSearchParams({
        groups: JSON.stringify(args.groupBy ?? [GROUP_BY_ITEM_SOURCE]),
        project_id: args.projectId,
        types: JSON.stringify(args.types ?? ['regular']),
      });
      const { status, message, json } = await rawFetch(
        'GET',
        '/v1/private/experiments/groups/aggregations',
        { query },
      );
      if (status !== 200) {
        throw new Error(
          `experimentGroupAggregations(${args.projectId}): expected 200, got ${status}: ${message}`,
        );
      }
      const content = (json as { content?: Record<string, unknown> } | null)?.content;
      if (typeof content !== 'object' || content === null) {
        throw new Error(
          `experimentGroupAggregations(${args.projectId}): the answer carried no 'content' map: ` +
            JSON.stringify(json),
        );
      }
      const groups: Record<string, ExperimentGroupAggregationRef> = {};
      for (const [value, node] of Object.entries(content)) {
        const group = node as { label?: unknown; aggregations?: unknown };
        const aggregations = group.aggregations;
        groups[value] = {
          label: typeof group.label === 'string' ? group.label : null,
          // `{}` only for a group the server sent no aggregations for at all,
          // which is a different answer from one whose aggregations omit the
          // pass-rate keys — both are readable here, neither is invented.
          aggregations:
            typeof aggregations === 'object' && aggregations !== null
              ? (aggregations as Record<string, unknown>)
              : {},
        };
      }
      return groups;
    },

    async findTestSuiteByName(name: string, projectName?: string): Promise<TestSuiteRef | null> {
      try {
        const dataset = await opik.api.datasets.getDatasetByIdentifier({
          datasetName: name,
          ...(projectName ? { projectName } : {}),
        });
        // Backend stores test suites and datasets on the same table, discriminated
        // by `type`. Require an explicit match: if `type` is missing or anything
        // other than 'evaluation_suite', this isn't a test suite.
        const typeFromBackend = (dataset as { type?: string }).type;
        if (typeFromBackend !== TEST_SUITE_TYPE) {
          return null;
        }
        return {
          id: String(dataset.id),
          name: dataset.name,
          description: dataset.description ?? null,
        };
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    async listTestSuitesWithPrefix(prefix: string): Promise<TestSuiteRef[]> {
      const page = await opik.api.datasets.findDatasets({ name: prefix, size: 500 });
      const content = page.content ?? [];
      return content
        .filter(
          (d) =>
            typeof d.name === 'string' &&
            d.name.startsWith(prefix) &&
            (d as { type?: string }).type === TEST_SUITE_TYPE,
        )
        .map((d) => ({
          id: String(d.id),
          name: d.name as string,
          description: d.description ?? null,
        }));
    },

    async getTestSuiteItems(suiteId: string): Promise<TestSuiteItemRef[]> {
      const page = await opik.api.datasets.getDatasetItems(suiteId);
      const content = page.content ?? [];
      return content.map((item) => ({
        id: String(item.id),
        data: (item.data ?? {}) as Record<string, unknown>,
      }));
    },

    getTrace: localGetTrace,

    /**
     * A trace's `input` and `output` exactly as stored, with no shape claimed.
     *
     * `TraceDetail.input` is typed as a record because every caller that reads
     * it asserts on which KEYS the SDK wrote. A spec whose whole subject is a
     * section that is deliberately NOT an object cannot use that type to prove
     * its own seed landed — and a seed that silently became `{"output": "x"}`
     * would make the test pass while exercising nothing.
     *
     * Returns null while the trace is not yet readable — the REST write answers
     * 201 before the row is queryable, so an immediate read-back after seeding
     * legitimately 404s. Callers poll rather than treating that as a failure,
     * the same way `getTrace` does.
     */
    async getTraceSections(
      traceId: string,
    ): Promise<{ input: unknown; output: unknown } | null> {
      try {
        const trace = await opik.api.traces.getTraceById(traceId);
        return { input: trace.input ?? null, output: trace.output ?? null };
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    /**
     * A trace's whole mutable payload — the read that can tell a merged update
     * from a replacing one.
     *
     * Returns null on 404, like `getTrace` and `getTraceSections`: the REST
     * write answers 201 before the row is queryable, so callers poll rather
     * than treating an immediate miss as a failure.
     */
    async getTracePayload(traceId: string): Promise<TracePayload | null> {
      try {
        const t = await opik.api.traces.getTraceById(traceId);
        return {
          id: String(t.id ?? ''),
          name: t.name ?? '',
          input: t.input ?? null,
          output: t.output ?? null,
          metadata: t.metadata ?? null,
          // Absent and empty are different answers here — see TracePayload.
          tags: t.tags ?? null,
          source: t.source ?? null,
        };
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    /**
     * `GET /v1/private/traces/{id}`, reduced to the metadata and the thread —
     * see `TraceMetadataRef`.
     *
     * Returns null on 404, like the two reads above it: a trace an OTLP export
     * minted is queryable a moment after the endpoint answered 200, so callers
     * poll rather than treating an immediate miss as a failure.
     */
    async getTraceMetadata(traceId: string): Promise<TraceMetadataRef | null> {
      try {
        const t = await opik.api.traces.getTraceById(traceId);
        return {
          id: String(t.id ?? ''),
          name: t.name ?? '',
          metadata: (t.metadata ?? null) as Record<string, unknown> | null,
          threadId: t.threadId ?? null,
        };
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    /**
     * `GET /v1/private/traces/{id}`, reduced to the fields that say whether the
     * writer ever closed the trace — see `TraceLifecycle`.
     */
    async getTraceLifecycle(traceId: string): Promise<TraceLifecycle | null> {
      try {
        const t = await opik.api.traces.getTraceById(traceId);
        return {
          id: String(t.id ?? ''),
          name: t.name ?? '',
          endTime: t.endTime ? new Date(t.endTime).toISOString() : null,
          errorInfo: t.errorInfo
            ? {
                exceptionType: t.errorInfo.exceptionType,
                message: t.errorInfo.message ?? null,
              }
            : null,
        };
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    /**
     * A trace's server-computed `duration`, in milliseconds.
     *
     * Read-only and derived from `start_time`/`end_time`, which is exactly why
     * a spec about a duration FILTER has to read it rather than assume it: the
     * filter matches on this number, so "the seed really is a 10-second trace"
     * is a precondition, not a restatement of what was written. A trace still
     * open, or one whose times did not survive ingest, has no duration at all
     * — `null` here, kept distinct from `0` so an unclosed trace cannot pass for
     * an instantaneous one.
     *
     * The pinned SDK's trace type has no `duration`, so this goes through
     * `rawFetch` like the other contract-level reads.
     */
    async getTraceDuration(traceId: string): Promise<number | null> {
      const { status, message, json } = await rawFetch('GET', `/v1/private/traces/${traceId}`);
      if (status === 404) return null;
      if (status !== 200) {
        throw new Error(`GET /v1/private/traces/${traceId} -> ${status}: ${message}`);
      }
      const duration = (json as { duration?: unknown } | null)?.duration;
      return typeof duration === 'number' ? duration : null;
    },

    /**
     * Every span on a trace, reduced to the fields a price resolution decides.
     *
     * Scoped by `projectId` as well as `traceId` because the spans listing is
     * project-scoped: without it the backend falls back to the Default Project
     * and answers with an empty page, which reads identically to "the trace has
     * no spans".
     */
    async listSpanCosts(args: { projectId: string; traceId: string }): Promise<SpanCostRef[]> {
      // `withRateLimitRetry`, for the same reason `listTrackedSpans` takes it:
      // the spans listing is limited per workspace (`getSpans:{workspaceId}`),
      // and every cost spec seeds a population and then polls this method until
      // it is queryable — so several of them running together on a shared cloud
      // workspace is precisely the burst the limit is there to shed. Unretried,
      // the 429 escapes from inside the caller's `expect.poll` and fails the
      // test, which reads like a pricing defect rather than an infrastructure
      // budget. Observed on staging: four cost tests failing all three attempts
      // on 429 alone, with the prices they assert never read at all.
      const content = await withRateLimitRetry(() =>
        fetchAllPages(
          (page) =>
            opik.api.spans.getSpansByProject({
              projectId: args.projectId,
              traceId: args.traceId,
              page,
              size: 100,
            }),
          100,
        ),
      );
      return content.map((s) => ({
        id: String(s.id ?? ''),
        name: s.name ?? '',
        model: s.model ?? null,
        provider: s.provider ?? null,
        totalEstimatedCost: s.totalEstimatedCost ?? null,
        usage: s.usage ?? null,
        totalEstimatedCostVersion: s.totalEstimatedCostVersion ?? null,
        metadata: (s.metadata ?? null) as Record<string, unknown> | null,
      }));
    },

    /**
     * Spans in a project, optionally narrowed to one trace.
     *
     * The `traceId`-less form is what makes a cascade assertion mean anything.
     * `GET /spans?trace_id=<deleted>` answering "0 spans" is not evidence the
     * cascade ran: a filter on a trace that no longer exists matches nothing
     * either way, so a delete that removed the trace and orphaned every span
     * would produce that same zero. Listing the whole project and naming the
     * spans that survived tells the two apart.
     *
     * `projectId` is mandatory for the same reason it is on `listSpanCosts`:
     * without it the backend falls back to the Default Project and answers with
     * an empty page, which again reads identically to "everything was deleted".
     */
    async listSpanRefs(args: { projectId: string; traceId?: string }): Promise<SpanRef[]> {
      const content = await fetchAllPages(
        (page) =>
          opik.api.spans.getSpansByProject({
            projectId: args.projectId,
            ...(args.traceId ? { traceId: args.traceId } : {}),
            page,
            size: 100,
          }),
        100,
      );
      return content.map((s) => ({
        id: String(s.id ?? ''),
        name: s.name ?? '',
        traceId: String(s.traceId ?? ''),
        parentSpanId: s.parentSpanId ? String(s.parentSpanId) : null,
      }));
    },

    /**
     * The named spans of a project, once EVERY one of them is queryable.
     *
     * For a SEED that has to read its own write back — an OTLP export whose
     * trace id the service minted, so the only way to learn it is to look at
     * the stored spans. A fixture cannot reach `expect.poll`: its setup runs
     * outside a test's assertion context, where a failed `expect` reports as an
     * internal error rather than as the seed having failed. So the wait lives
     * here, and the message it throws is a sentence about the export.
     *
     * Waits for ALL the names, not the first: an export's spans become
     * queryable independently, and a seed that resolved a trace id from the one
     * span that had landed would hand over a half-visible project for the
     * assertions to race. Returns exactly the named spans, so a caller can
     * still assert the project's whole population itself — this is the seed's
     * own check, not a substitute for it.
     */
    async waitForNamedSpans(args: {
      projectId: string;
      names: string[];
      timeoutMs?: number;
    }): Promise<TrackedSpanRef[]> {
      const wanted = new Set(args.names);
      const deadline = Date.now() + (args.timeoutMs ?? 60_000);
      let seen: string[] = [];
      for (;;) {
        const stored = await listTrackedSpansFor(args.projectId);
        const named = stored.filter((span) => wanted.has(span.name));
        if (named.length === wanted.size) return named;
        seen = named.map((span) => span.name);
        if (Date.now() > deadline) {
          const missing = args.names.filter((name) => !seen.includes(name));
          throw new Error(
            `waitForNamedSpans: ${missing.length} of ${args.names.length} span(s) never became ` +
              `queryable in project ${args.projectId} — missing ${missing.join(', ')}`,
          );
        }
        await new Promise((resolve) => setTimeout(resolve, 1_000));
      }
    },

    /**
     * Every span in a project, with the whole set of fields a tracker writes.
     *
     * Project-wide and unfiltered on purpose. A spec about an integration
     * tracker is asserting the span population a sequence of calls produced —
     * most sharply, that a STREAMED call produced one span and not one per
     * chunk — and a read narrowed to the spans it expected could not see an
     * extra one. `projectId` is mandatory for the reason `listSpanRefs` gives:
     * without it the backend answers over the Default Project, which reads
     * identically to "the tracker wrote nothing".
     */
    async listTrackedSpans(args: { projectId: string }): Promise<TrackedSpanRef[]> {
      return listTrackedSpansFor(args.projectId);
    },

    /**
     * One page of a PROJECT-level `GET /v1/private/traces` or `/v1/private/spans`,
     * carrying `sortable_by` and whatever `sorting` and `truncate` were asked for.
     *
     * Through `rawFetch` rather than the pinned SDK for two reasons the generated
     * client cannot serve: it drops `sortable_by` from the envelope entirely, and
     * it has no `truncate` parameter at all — so the two signals this read exists
     * to report would both be invisible.
     *
     * `sorting` travels as the grids serialise it (`[{"field":…,"direction":…}]`),
     * which is the WIRE shape and deliberately not the TanStack `{id, desc}` shape
     * the URL carries; a spec asserting both is asserting that the table and the
     * API agree, so the two must be spelled separately.
     */
    async listLogsPage(args: {
      entity: 'traces' | 'spans';
      projectId: string;
      sorting?: BackendSort[];
      truncate?: boolean;
      size?: number;
    }): Promise<LogsReadPage> {
      const query = new URLSearchParams({
        project_id: args.projectId,
        page: '1',
        size: String(args.size ?? 100),
      });
      if (args.sorting?.length) query.set('sorting', JSON.stringify(args.sorting));
      // Only when asked: the endpoint's default is false, and sending
      // `truncate=false` explicitly is a different request from sending nothing.
      if (args.truncate !== undefined) query.set('truncate', String(args.truncate));

      // `withRateLimitRetry`, for the reason `listSpanCosts` and
      // `listTrackedSpans` take it: the traces and spans listings are limited
      // per workspace, and the specs here necessarily issue a burst — an
      // ingestion poll, then one read per direction per entity. Observed on
      // staging: this method answering 429 on all three attempts of a 4-worker
      // run of the whole branch, which reads exactly like the sort being broken.
      //
      // A longer ladder than the default because every caller reads inside an
      // `expect.poll`, which does not swallow a throw: a 429 outlasting the
      // ladder escapes and fails the test rather than being polled again. ~2
      // minutes of stand-off covers a whole-branch run; past that it is not a
      // burst and the error should surface.
      const { json } = await withRateLimitRetry(
        async () => {
          const result = await rawFetch('GET', `/v1/private/${args.entity}`, { query });
          if (result.status !== 200) {
            throw new Error(
              `listLogsPage(${args.entity} of project ${args.projectId}): expected 200, ` +
                `got ${result.status}: ${result.message}`,
            );
          }
          return result;
        },
        [2_000, 5_000, 10_000, 20_000, 30_000, 30_000, 30_000],
      );
      const page = (json ?? {}) as {
        total?: number;
        sortable_by?: unknown;
        content?: Array<Record<string, unknown>>;
      };
      if (typeof page.total !== 'number') {
        throw new Error(
          `listLogsPage(${args.entity}): 200 response carried no numeric 'total' — ` +
            'the envelope is what a dropped row shows up in, so it cannot be assumed.',
        );
      }
      // Asserted rather than defaulted to `[]`: "the gate withdrew sorting" and
      // "the endpoint stopped reporting the field" are different findings, and
      // coalescing them would retire the only signal the gate has.
      if (!Array.isArray(page.sortable_by)) {
        throw new Error(
          `listLogsPage(${args.entity}): 200 response carried no 'sortable_by' array — ` +
            'that field is the dynamic-sorting gate\'s only external signal.',
        );
      }
      return {
        total: page.total,
        sortableBy: page.sortable_by.map(String),
        rows: (page.content ?? []).map((r) => ({
          id: String(r.id ?? ''),
          name: String(r.name ?? ''),
          duration: typeof r.duration === 'number' ? r.duration : null,
          // Left exactly as sent, `undefined` included: a key the slim path
          // omitted and one it blanked are different answers.
          input: r.input,
          output: r.output,
          metadata: r.metadata,
        })),
      };
    },

    /**
     * One page of `GET /v1/private/spans` for a trace, envelope and all.
     *
     * Distinct from `listSpanRefs`, which pages the whole project through
     * `fetchAllPages` and therefore throws the envelope away. The envelope is
     * the subject here: opik#8595's silent failure is the driver DISCARDING a
     * row whose parent mapping threw, which leaves `total` greater than the
     * number of rows returned on a 200 response. A reader that only collected
     * rows sees a trace that lost its root span and nothing else.
     *
     * Through `rawFetch` rather than the pinned SDK so the parent arrives
     * exactly as the server spells it. The generated client types
     * `parentSpanId` as an optional string, which cannot distinguish "the
     * server said null" from "the server omitted the key" — and post-cutover
     * that distinction is the whole read mapping.
     */
    async listSpansPage(args: {
      projectId: string;
      traceId: string;
      size?: number;
    }): Promise<SpanReadPage> {
      // `withRateLimitRetry` with `listLogsPage`'s longer ladder, for its
      // reason: the spans listing is limited per workspace, and most callers
      // poll this as an ingestion check inside an `expect.poll`, which does not
      // swallow a 429.
      const { json } = await withRateLimitRetry(
        async () => {
          const result = await rawFetch('GET', '/v1/private/spans', {
            query: new URLSearchParams({
              project_id: args.projectId,
              trace_id: args.traceId,
              page: '1',
              size: String(args.size ?? 100),
            }),
          });
          if (result.status !== 200) {
            throw new Error(
              `listSpansPage(trace ${args.traceId}): expected 200, got ${result.status}: ${result.message}`,
            );
          }
          return result;
        },
        [2_000, 5_000, 10_000, 20_000, 30_000, 30_000, 30_000],
      );
      const page = json as {
        total?: number;
        content?: Array<{
          id?: string;
          name?: string;
          parent_span_id?: string | null;
          usage?: Record<string, number> | null;
          total_estimated_cost?: number | null;
        }>;
      };
      if (typeof page.total !== 'number') {
        throw new Error(
          `listSpansPage(trace ${args.traceId}): 200 response carried no numeric 'total' — ` +
            'the envelope is what a dropped row shows up in, so it cannot be assumed.',
        );
      }
      return {
        total: page.total,
        spans: (page.content ?? []).map((s) => ({
          id: String(s.id ?? ''),
          name: String(s.name ?? ''),
          // A root span's parent reads back as null post-cutover; the key is
          // absent pre-cutover. Both mean "no parent" and must map to null,
          // while any other value is a real parent.
          parentSpanId: s.parent_span_id ? String(s.parent_span_id) : null,
          usage: s.usage ?? null,
          totalEstimatedCost: s.total_estimated_cost ?? null,
        })),
      };
    },

    /**
     * `GET /v1/private/spans/exists` — the LIMIT-1 existence probe behind the
     * Logs page's empty state (opik#9599, OPIK-9219).
     *
     * This is not "the project has spans" read through a cheaper door, and a
     * caller must not treat it as interchangeable with a size-1 listing. The
     * Logs Spans tab decides between two visually different empty states from
     * exactly this answer and nothing else: `showEmptyState` in
     * `TracesSpansTab` is `!hasProjectData && rows.length === 0`, so a `false`
     * here renders the SDK onboarding panel ("No spans yet", Quickstart guide)
     * while a `true` over an empty list renders "No matching results". A probe
     * that wrongly answered `false` therefore tells a user whose project is
     * full of spans that they have never logged one — which reads as data loss
     * rather than as a filter that matched nothing.
     *
     * `source` is the parameter that makes it non-trivial, and it is omitted
     * rather than defaulted: `source=sdk` (what the page sends, matching its
     * own `logsSource: LOGS_SOURCE.sdk` listing) and no `source` at all are
     * different questions, and a project whose only spans are
     * experiment/playground/optimization/evaluator rows answers `true` to the
     * second and `false` to the first. Defaulting either way here would hide
     * that from the caller. Note `Source.legacyFallbackDbValue`: `sdk` also
     * matches legacy `unknown` rows, so `sdk` is not simply "source = 'sdk'".
     *
     * Returns the boolean the envelope carries, and throws on anything that is
     * not a 200 with a boolean `exists` — an endpoint that answered 404, or
     * 200 with a differently-shaped body, would otherwise come back as a
     * perfectly plausible `false` and satisfy every "this project is empty"
     * assertion in the suite.
     */
    async spansExist(args: {
      projectId: string;
      /** Omit to probe ANY source; `'sdk'` is what the Logs page sends. */
      source?: 'sdk' | 'experiment' | 'playground' | 'optimization' | 'evaluator';
    }): Promise<boolean> {
      const query = new URLSearchParams({ project_id: args.projectId });
      if (args.source !== undefined) query.set('source', args.source);

      // `withRateLimitRetry`, for the reason `listSpanCosts` and `listLogsPage`
      // take it: `/spans/exists` is limited per workspace alongside the rest of
      // the spans surface (`getSpans:{workspaceId}`), and the specs on this
      // probe necessarily issue a burst — one call per project per source, four
      // or more per test. Observed on staging during the 2.3.7 release pass:
      // this method answering 429 on every attempt, which surfaced as the probe
      // reporting the wrong answer about an empty project rather than as a
      // budget problem.
      //
      // A longer ladder than the default because callers read this inside an
      // `expect.poll`, which does not swallow a throw: a 429 outlasting the
      // ladder escapes and fails the test instead of being polled again.
      const { status, message, json } = await withRateLimitRetry(
        async () => {
          const result = await rawFetch('GET', '/v1/private/spans/exists', { query });
          // Thrown so `withRateLimitRetry` can see the 429; every other status
          // is re-reported below, unretried, exactly as before.
          if (result.status === 429) {
            throw new Error(
              `GET /v1/private/spans/exists (project ${args.projectId}` +
                `${args.source ? `, source ${args.source}` : ', any source'}) -> 429: ${result.message}`,
            );
          }
          return result;
        },
        [2_000, 5_000, 10_000, 20_000, 30_000, 30_000, 30_000],
      );
      if (status !== 200) {
        throw new Error(
          `GET /v1/private/spans/exists (project ${args.projectId}` +
            `${args.source ? `, source ${args.source}` : ', any source'}) -> ${status}: ${message}`,
        );
      }
      const exists = (json as { exists?: unknown } | null)?.exists;
      if (typeof exists !== 'boolean') {
        throw new Error(
          `GET /v1/private/spans/exists (project ${args.projectId}) answered 200 with no ` +
            `boolean 'exists' (body: ${JSON.stringify(json)}) — a missing field must not be ` +
            'read as "no spans".',
        );
      }
      return exists;
    },

    /**
     * `PATCH /v1/private/spans/{id}`, reporting the status instead of throwing.
     *
     * The rejection IS the contract: `SpanService.update` refuses an update
     * whose `parent_span_id` disagrees with the stored one with a 409, and
     * opik#8595's silent failure mode skips that guard entirely — so a spec has
     * to be able to send the conflicting update and read the refusal, which the
     * pinned SDK turns into a thrown error with the body discarded.
     *
     * `parentSpanId` is deliberately three-valued. Omitted sends no key at all,
     * which is what an ordinary SDK update looks like and what must leave a
     * root's parent alone; a string sends that parent, which is what the guard
     * exists to refuse.
     */
    async updateSpan(args: {
      spanId: string;
      projectName: string;
      traceId: string;
      parentSpanId?: string;
      output?: TraceJsonSection;
      /**
       * Tags, and nothing else — the smallest possible update, which is what
       * makes it the sharpest probe of the read path underneath.
       *
       * `SpanService.update` resolves the existing row before merging, and when
       * that lookup misses, the update falls through to a partial INSERT that
       * answers 204 and quietly drops every field the request did not carry. A
       * tags-only PATCH therefore has the largest blast radius of any update
       * available: everything else the span holds is absent from the body, so
       * everything else is what a missed lookup destroys.
       */
      tags?: string[];
      /**
       * Metadata, for an update that has to carry a payload FIELD rather than
       * only a tag.
       *
       * Needed by the update-before-create case (opik#9146): the merge there is
       * only observable if the update and the create each contribute a field the
       * other does not, so the update has to write something the create is
       * silent about. A tags-only PATCH cannot show which side won a payload.
       */
      metadata?: Record<string, unknown>;
      /**
       * `total_estimated_cost` — a cost the CLIENT is asserting, as an SDK that
       * priced the call itself sends it.
       *
       * Sent only when supplied, and `0` is a value this sends rather than
       * omits. That is the whole point of it: opik#9359 rewrote which side of
       * the span merge decides the stored cost, and the case it changed is a
       * cost of **0** arriving on an update — which pre-9359 `multiIf` chains
       * discarded in favour of whatever was already stored, so a cost zeroed by
       * its producer kept showing the previous amount. A parameter that treated
       * 0 as "not supplied" could not reach that branch at all.
       *
       * Pairs with `model`/`provider`/`usage` below for the UPDATE that
       * re-prices: those decide what the server would resolve, this decides
       * what the client asserts instead.
       */
      totalEstimatedCost?: number;
      /**
       * The span's `end_time` — the field every real end-of-span update carries
       * and nothing else here could send.
       *
       * The ordinary SDK update is "the call finished": an `output` and an
       * `end_time`, and no cost and no usage at all. That is the shape
       * opik#9359's merge has to leave a stored cost alone for, and without an
       * `end_time` the probe would be an update no producer actually sends.
       */
      endTime?: Date;
      /**
       * `model`, `provider` and `usage` on the UPDATE — the inputs server-side
       * pricing resolves a cost FROM, arriving on the second write rather than
       * the first.
       *
       * Deliberately added rather than left to `createSpan`, which was this
       * parameter set's only home until opik#9359. `SpanDAO`'s merge now takes
       * "the update's value wins, even at 0", so what a re-pricing update
       * resolves to is what decides whether a correct stored cost survives it —
       * and an update whose `usage` prices to nothing (all-zero counts, or an
       * unknown model) is the exact shape manual verification item 2 of the
       * 2.4.4 release asks about. No other write can express it: `createSpan`
       * sends these on the POST, where they are the first and only answer.
       *
       * Sent independently of `totalEstimatedCost`, because the pair of them is
       * the question: a client cost arriving with pricing inputs beside it must
       * stay the client's (blank version), never be restamped as Opik-priced.
       */
      model?: string;
      provider?: string;
      usage?: Record<string, number>;
    }): Promise<RawApiResult> {
      const { status, message } = await rawFetch('PATCH', `/v1/private/spans/${args.spanId}`, {
        body: {
          project_name: args.projectName,
          trace_id: args.traceId,
          ...(args.parentSpanId === undefined ? {} : { parent_span_id: args.parentSpanId }),
          ...(args.output === undefined ? {} : { output: args.output }),
          ...(args.tags === undefined ? {} : { tags: args.tags }),
          ...(args.metadata === undefined ? {} : { metadata: args.metadata }),
          ...(args.endTime === undefined ? {} : { end_time: args.endTime.toISOString() }),
          ...(args.model === undefined ? {} : { model: args.model }),
          ...(args.provider === undefined ? {} : { provider: args.provider }),
          // `=== undefined` for the same reason the cost below takes it: an
          // all-zero `usage` map is a value a caller means to send, and a
          // truthiness test on an object would pass it through anyway while
          // quietly disagreeing with the cost's rule one line down.
          ...(args.usage === undefined ? {} : { usage: args.usage }),
          // `=== undefined`, never a truthiness test: a cost of 0 is the value
          // this parameter exists to be able to send. See its doc comment.
          ...(args.totalEstimatedCost === undefined
            ? {}
            : { total_estimated_cost: args.totalEstimatedCost }),
        },
      });
      return { status, message };
    },

    /**
     * The comment texts on one span, newest-first as the API returns them.
     *
     * A span comment is written against the span's PROJECT, which the backend
     * has to resolve from the span id (`getProjectIdFromSpan`) — a read that
     * opik#8537 put a week bound on. A bound that misses makes the project
     * unresolvable, so the write either fails or attaches nowhere; reading the
     * comments back off the span is what tells those apart from "it worked".
     *
     * Throws on a missing span rather than returning `[]`: an absent span and a
     * span with no comments are exactly what a caller here is distinguishing.
     */
    async listSpanComments(spanId: string): Promise<string[]> {
      const { status, message, json } = await rawFetch('GET', `/v1/private/spans/${spanId}`);
      if (status !== 200) {
        throw new Error(`GET /v1/private/spans/${spanId} -> ${status}: ${message}`);
      }
      const comments = (json as { comments?: unknown } | null)?.comments;
      if (!Array.isArray(comments)) return [];
      return comments.map((c) => String((c as { text?: unknown }).text ?? ''));
    },

    /**
     * A span's whole stored payload, as `GET /v1/private/spans/{id}` answers it.
     *
     * The span counterpart of `getTracePayload`, and it exists for the same
     * reason: `SpanDetail` is shaped for feedback-score reads and flattens away
     * `input`, `metadata`, `tags`, `type` and `project_id` — which are exactly
     * the fields an update that failed to resolve its target row silently
     * drops. A spec asserting that a tags-only PATCH preserved the span cannot
     * use a shape that never carried the fields at risk.
     *
     * Every field is kept as the server sent it, `null` for absent, so the spec
     * compares answers rather than defaults.
     */
    async getSpanPayload(spanId: string): Promise<SpanPayload | null> {
      const { status, message, json } = await rawFetch('GET', `/v1/private/spans/${spanId}`);
      if (status === 404) return null;
      if (status !== 200) {
        throw new Error(`GET /v1/private/spans/${spanId} -> ${status}: ${message}`);
      }
      const s = (json ?? {}) as Record<string, unknown>;
      return {
        id: String(s.id ?? ''),
        name: typeof s.name === 'string' ? s.name : '',
        type: typeof s.type === 'string' ? s.type : null,
        traceId: typeof s.trace_id === 'string' ? s.trace_id : null,
        projectId: typeof s.project_id === 'string' ? s.project_id : null,
        input: (s.input ?? null) as Record<string, unknown> | null,
        output: (s.output ?? null) as Record<string, unknown> | null,
        metadata: (s.metadata ?? null) as Record<string, unknown> | null,
        // Absent and empty are different answers: a span that never had tags
        // and one whose tags an update wiped are precisely what a caller here
        // is telling apart.
        tags: Array.isArray(s.tags) ? s.tags.map(String) : null,
        // Typeof-checked rather than `?? null`: 0 is a value the server can
        // legitimately send for a cost (the organization-priced free span), and
        // `|| null` would erase it — so the test is spelled out to make the
        // choice explicit. Anything non-numeric, the key being absent included,
        // is "the server stored no cost".
        totalEstimatedCost:
          typeof s.total_estimated_cost === 'number' ? s.total_estimated_cost : null,
        totalEstimatedCostVersion:
          typeof s.total_estimated_cost_version === 'string'
            ? s.total_estimated_cost_version
            : null,
      };
    },

    /**
     * `GET /v1/private/spans/{id}` with its STATUS returned rather than thrown
     * on — `{ status, message, span }`.
     *
     * The sibling of `getSpanPayload`, and it exists because for one question
     * the status IS the claim: a span id written under more than one project
     * makes the by-ids query fan out to a row per project, and before
     * opik#9311 the single-item reducer behind `SpanDAO.getById` answered that
     * with `IndexOutOfBoundsException` — a hard 500 on a span detail read.
     * `getSpanPayload` throws for any non-200/404, which turns "the endpoint
     * answered 500" into an exception indistinguishable from a transport
     * failure and gives a spec no way to say which it saw. Same choice
     * `postOtelExport` makes, for the same reason.
     *
     * `span` is the parsed payload on a 200 and `null` on anything else, so a
     * caller asserts the status first and only then reads the body — never the
     * other way round, where an absent payload would read as an absent field.
     */
    async readSpanById(
      spanId: string,
    ): Promise<{ status: number; message: string; span: SpanPayload | null }> {
      const { status, message, json } = await rawFetch('GET', `/v1/private/spans/${spanId}`);
      if (status !== 200) return { status, message, span: null };
      const s = (json ?? {}) as Record<string, unknown>;
      return {
        status,
        message,
        span: {
          id: String(s.id ?? ''),
          name: typeof s.name === 'string' ? s.name : '',
          type: typeof s.type === 'string' ? s.type : null,
          traceId: typeof s.trace_id === 'string' ? s.trace_id : null,
          projectId: typeof s.project_id === 'string' ? s.project_id : null,
          input: (s.input ?? null) as Record<string, unknown> | null,
          output: (s.output ?? null) as Record<string, unknown> | null,
          metadata: (s.metadata ?? null) as Record<string, unknown> | null,
          tags: Array.isArray(s.tags) ? s.tags.map(String) : null,
          // Mapped exactly as `getSpanPayload` does, and for the same reason: 0
          // is a cost the server can legitimately send, so `?? null` would
          // erase it.
          totalEstimatedCost:
            typeof s.total_estimated_cost === 'number' ? s.total_estimated_cost : null,
          totalEstimatedCostVersion:
            typeof s.total_estimated_cost_version === 'string'
              ? s.total_estimated_cost_version
              : null,
        },
      };
    },

    /**
     * `POST /v1/private/spans/batch` — many spans in one request.
     *
     * The only way to seed a span population large enough to page. Writing them
     * one at a time through `createSpan` is both slow and the fastest route to
     * the workspace ingestion rate limit, which surfaces as a seed that half
     * landed — the worst possible input to a spec whose subject is "every span
     * comes back exactly once".
     *
     * Each span's `source` defaults to `sdk`, which is what the Logs page
     * filters every span read on. The write does not default it — `SpanDAO`
     * binds NULL for an absent one — so a batch seeded without it lands, is
     * readable by id, and never appears in the table.
     */
    async createSpansBatch(args: {
      projectName: string;
      spans: SpanBatchSeed[];
    }): Promise<void> {
      // The endpoint's own cap. Chunking here would hide from the caller that
      // the seed is no longer one atomic write, which a paging spec cares about.
      if (args.spans.length < 1 || args.spans.length > 1000) {
        throw new Error(
          `createSpansBatch: the endpoint accepts 1..1000 spans, got ${args.spans.length}`,
        );
      }
      const now = new Date();
      await postSeedWrite(
        '/v1/private/spans/batch',
        `createSpansBatch of ${args.spans.length} into '${args.projectName}'`,
        {
          spans: args.spans.map((span) => ({
            id: span.id,
            trace_id: span.traceId,
            project_name: args.projectName,
            name: span.name,
            source: span.source ?? 'sdk',
            type: span.type ?? 'general',
            ...(span.parentSpanId === undefined ? {} : { parent_span_id: span.parentSpanId }),
            ...(span.input === undefined ? {} : { input: span.input }),
            ...(span.output === undefined ? {} : { output: span.output }),
            start_time: (span.startTime ?? now).toISOString(),
            end_time: (span.endTime ?? now).toISOString(),
            ...(span.model === undefined ? {} : { model: span.model }),
            ...(span.provider === undefined ? {} : { provider: span.provider }),
            ...(span.usage === undefined ? {} : { usage: span.usage }),
            ...(span.tags === undefined ? {} : { tags: span.tags }),
            ...(span.totalEstimatedCost === undefined
              ? {}
              : { total_estimated_cost: span.totalEstimatedCost }),
            ...(span.metadata === undefined ? {} : { metadata: span.metadata }),
            ...(span.errorInfo === undefined
              ? {}
              : {
                  error_info: {
                    exception_type: span.errorInfo.exceptionType,
                    message: span.errorInfo.message,
                    traceback: span.errorInfo.traceback,
                  },
                }),
          })),
        },
        204,
      );
    },

    /**
     * One page of `GET /v1/private/spans`, as the Logs table asks for it.
     *
     * Deliberately NOT `fetchAllPages`: the paging itself is what a caller of
     * this is testing, so the page boundary has to stay visible. `truncate`
     * keeps the payload slim — these callers only ever read ids.
     */
    async listSpanIdsPage(args: {
      projectId: string;
      page: number;
      size: number;
    }): Promise<SpanIdPage> {
      // Both retries: `withReadRetry` for an ingress 5xx blip, and
      // `withRateLimitRetry` because paging a population is a burst of reads
      // against a per-workspace limit.
      const answer = await withRateLimitRetry(() =>
        withReadRetry(() =>
          opik.api.spans.getSpansByProject({
            projectId: args.projectId,
            page: args.page,
            size: args.size,
            truncate: true,
          }),
        ),
      );
      return {
        ids: (answer.content ?? []).map((s) => String(s.id ?? '')),
        page: answer.page ?? args.page,
        size: answer.size ?? 0,
        total: answer.total ?? 0,
      };
    },

    /**
     * One page of `GET /v1/private/traces` under a free-text `search`, as the
     * Logs page's "Search by anything" box asks for it.
     *
     * Separate from `listTraceIds`, which takes structured `filters` only and
     * throws the envelope away. `search` reaches an entirely different branch of
     * `TraceDAO` — `ilike('%term%')` across id, name, input, output, metadata,
     * error_info, tags and thread_id, plus (opik#8767) a week pre-pass that
     * bounds the scan to the weeks the project actually has rows in. Its failure
     * mode is rows silently missing from results, counts and stats with no
     * error, so `total` has to come back with the ids rather than be inferred
     * from them.
     *
     * `search` and `filters` are both optional and compose: the page sends them
     * together when a chip is applied beside a search term, and the server is
     * expected to intersect them.
     *
     * Deliberately NOT `fetchAllPages` — a caller of this is usually walking the
     * page boundary on purpose, which is where a cursor that loses a row shows
     * up. Both retries for the same reasons `listSpanIdsPage` takes them.
     */
    async searchTraceIdsPage(args: {
      projectId: string;
      search?: string;
      filters?: BackendFilter[];
      page?: number;
      size?: number;
    }): Promise<EntityIdPage> {
      const answer = await withRateLimitRetry(() =>
        withReadRetry(() =>
          opik.api.traces.getTracesByProject({
            projectId: args.projectId,
            page: args.page ?? 1,
            size: args.size ?? 200,
            truncate: true,
            ...(args.search === undefined ? {} : { search: args.search }),
            ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
          }),
        ),
      );
      return {
        ids: (answer.content ?? []).map((t) => String(t.id ?? '')),
        page: answer.page ?? args.page ?? 1,
        size: answer.size ?? 0,
        total: answer.total ?? 0,
      };
    },

    /**
     * The span counterpart of `searchTraceIdsPage`.
     *
     * Its own method rather than a flag, because the two reads are different
     * endpoints with different search clauses: `SpanDAO` additionally matches
     * `trace_id`, `type`, `model` and `provider`, so a term that is exact over
     * traces is not automatically exact over spans. A spec asserting exactness
     * on both has to drive both.
     */
    async searchSpanIdsPage(args: {
      projectId: string;
      search?: string;
      filters?: BackendFilter[];
      page?: number;
      size?: number;
    }): Promise<EntityIdPage> {
      const answer = await withRateLimitRetry(() =>
        withReadRetry(() =>
          opik.api.spans.getSpansByProject({
            projectId: args.projectId,
            page: args.page ?? 1,
            size: args.size ?? 200,
            truncate: true,
            ...(args.search === undefined ? {} : { search: args.search }),
            ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
          }),
        ),
      );
      return {
        ids: (answer.content ?? []).map((s) => String(s.id ?? '')),
        page: answer.page ?? args.page ?? 1,
        size: answer.size ?? 0,
        total: answer.total ?? 0,
      };
    },

    /**
     * `GET /v1/private/spans` under structured `filters`, reporting the STATUS
     * instead of throwing on it.
     *
     * Separate from `searchSpanIdsPage`, which goes through the pinned SDK and
     * so raises on any non-2xx with the body discarded. For a filter field the
     * refusal IS the contract: an operator the backend cannot serve on that
     * field must answer 400 naming it, and a 200 carrying rows would mean the
     * filter had been silently dropped — the two are indistinguishable to a
     * caller that can only see a thrown error.
     *
     * `filters` is `unknown[]` and sent verbatim so a caller can drive the
     * exact payload the front end emits, empty-string `type`/`key`/`value`
     * included, rather than a tidied-up copy of it.
     *
     * `total` is `null` when the answer carried no numeric one, which is what a
     * rejection looks like: a caller asserting on a population must assert the
     * status first rather than read a defaulted zero as an empty result.
     */
    async listSpanIdsByFilter(args: {
      projectId: string;
      filters?: unknown[];
      page?: number;
      size?: number;
    }): Promise<RawApiResult & { ids: string[]; total: number | null }> {
      const query = new URLSearchParams({
        project_id: args.projectId,
        page: String(args.page ?? 1),
        size: String(args.size ?? 200),
        truncate: 'true',
      });
      if (args.filters?.length) query.set('filters', JSON.stringify(args.filters));
      // Retried on the status rather than through `withRateLimitRetry`, which
      // only sees a THROWN rate-limit error: `rawFetch` reports a 429 as a
      // status, so the shared helper would pass it straight through and the
      // caller would read a shed read as an empty project. The ladder is
      // `listSpansPage`'s, for its reason — the spans listing is limited per
      // workspace and these callers poll it while a seed becomes queryable.
      let answer = await rawFetch('GET', '/v1/private/spans', { query });
      for (const standoff of [2_000, 5_000, 10_000, 20_000]) {
        if (answer.status !== 429) break;
        await new Promise((resolve) => setTimeout(resolve, standoff));
        answer = await rawFetch('GET', '/v1/private/spans', { query });
      }
      const { status, message, json } = answer;
      const body = json as { total?: unknown; content?: Array<{ id?: unknown }> } | null;
      return {
        status,
        message,
        ids: (body?.content ?? []).map((s) => String(s.id ?? '')),
        total: typeof body?.total === 'number' ? body.total : null,
      };
    },

    /**
     * `GET /v1/private/traces/stats` or `/v1/private/spans/stats` — the numbers
     * the Logs page renders beside its table, under the same `search` and
     * `filters` the listing was read with.
     *
     * One method over both entities because a caller asserting that the stats
     * agree with the listing has to ask the same question of both, and two
     * near-identical methods is how the two drift apart.
     *
     * Returns the list verbatim (see `ProjectStatRef`): an empty `stats` array
     * is this endpoint's real answer for a search that matches nothing, so the
     * caller must assert the stat it wants is PRESENT before reading it. A
     * stat arriving with no name is treated as a malformed response and thrown
     * rather than skipped — dropping it would turn it into a missing stat,
     * which is the very thing a caller is trying to tell apart.
     */
    async entityStats(args: {
      entity: 'traces' | 'spans';
      projectId: string;
      search?: string;
      filters?: BackendFilter[];
    }): Promise<ProjectStatRef[]> {
      const request = {
        projectId: args.projectId,
        ...(args.search === undefined ? {} : { search: args.search }),
        ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
      };
      const answer = await withRateLimitRetry(() =>
        withReadRetry(() =>
          args.entity === 'traces'
            ? opik.api.traces.getTraceStats(request)
            : opik.api.spans.getSpanStats(request),
        ),
      );
      return (answer.stats ?? []).map((stat) => {
        if (typeof stat.name !== 'string' || stat.name === '') {
          throw new Error(
            `entityStats(${args.entity}): a stat arrived with no name: ${JSON.stringify(stat)}`,
          );
        }
        return {
          name: stat.name,
          type: String(stat.type),
          // `value` only exists on the COUNT/AVG arms of the union; a
          // PERCENTAGE carries `p50/p90/p99` instead. Kept as whatever the
          // server sent so a caller reading a count asserts on a number and one
          // reading duration asserts on the object.
          value: (stat as { value?: unknown }).value,
        };
      });
    },

    /**
     * `POST /v1/private/spans/search` — the cursor-paged read, which is a
     * different query from the offset-paged listing above and not a wrapper
     * around it.
     *
     * Written by hand rather than through `rawFetch` because the endpoint
     * answers `application/octet-stream`: one JSON object per line, streamed.
     * `rawFetch` would `JSON.parse` the whole body, fail, and hand back the raw
     * text as a "message" — which reads like an error response rather than a
     * successful stream.
     *
     * A line that carries no `id` is treated as the stream's error object and
     * thrown. The streamer really does emit one mid-stream on failure, and
     * silently skipping it would turn a truncated answer into a short page —
     * exactly the symptom a paging spec is supposed to catch.
     *
     * `filters` is sent verbatim when given, as the offset listing takes it.
     * The two reads build their WHERE clause from the same
     * `FilterQueryBuilder`, but they are different queries with different
     * windows — so a filter honoured by one says nothing about the other, and a
     * caller asserting a filter partitions a project has to drive both.
     */
    async searchSpanIds(args: {
      projectId: string;
      limit: number;
      lastRetrievedId?: string;
      filters?: unknown[];
    }): Promise<string[]> {
      const headers: Record<string, string> = {
        Accept: 'application/octet-stream',
        'Content-Type': 'application/json',
        'Comet-Workspace': env.workspace,
      };
      const key = apiKey ?? env.apiKey;
      if (key) headers['Authorization'] = key;

      // Rate-limited per workspace (`search_spans:{workspaceId}`), and draining
      // by cursor is by definition a burst — see `withRateLimitRetry`.
      const text = await withRateLimitRetry(async () => {
        const res = await fetch(`${env.apiBaseUrl}/v1/private/spans/search`, {
          method: 'POST',
          headers,
          body: JSON.stringify({
            project_id: args.projectId,
            limit: args.limit,
            truncate: true,
            ...(args.filters?.length ? { filters: args.filters } : {}),
            ...(args.lastRetrievedId ? { last_retrieved_id: args.lastRetrievedId } : {}),
          }),
        });
        const body = await res.text();
        if (!res.ok) {
          throw new Error(`POST /v1/private/spans/search -> ${res.status}: ${body.slice(0, 300)}`);
        }
        return body;
      });

      const ids: string[] = [];
      for (const line of text.split('\n')) {
        const trimmed = line.trim();
        if (!trimmed) continue;
        const parsed = JSON.parse(trimmed) as { id?: unknown };
        if (typeof parsed.id !== 'string') {
          throw new Error(
            `POST /v1/private/spans/search streamed a non-span line: ${trimmed.slice(0, 300)}`,
          );
        }
        ids.push(parsed.id);
      }
      return ids;
    },

    /**
     * Attach a feedback score to a trace, so a delete has a dependent row to
     * cascade to. `source: 'sdk'` matches how a logged score arrives.
     *
     * `reason` is the free-text justification an LLM-judge metric uploads
     * beside its value — the same field the annotate textarea writes, but from
     * the other author. Omitted entirely when not given, rather than sent as
     * null: the two are distinguishable downstream, and every caller that
     * predates this argument means "no reason", not "reason cleared".
     */
    async addTraceFeedbackScore(args: {
      traceId: string;
      name: string;
      value: number;
      reason?: string;
    }): Promise<void> {
      await opik.api.traces.addTraceFeedbackScore(args.traceId, {
        body: {
          name: args.name,
          value: args.value,
          source: 'sdk',
          ...(args.reason === undefined ? {} : { reason: args.reason }),
        },
      });
    },

    /**
     * `PUT /v1/private/traces/feedback-scores` — many scores, many traces, one
     * request.
     *
     * Not a convenience over `addTraceFeedbackScore`: that one addresses the
     * trace by id through `POST /v1/private/traces/{id}/feedback-scores`, which
     * 404s until the trace itself is readable — so a seed that scores a trace
     * it wrote moments ago is a race, and the failure lands on the seeding step
     * rather than on anything a spec is asserting. The batch endpoint scopes by
     * `project_name` and the write merges, so it is stable immediately after
     * the trace write and needs no poll.
     */
    async setTraceFeedbackScores(args: {
      projectName: string;
      scores: Array<{ traceId: string; name: string; value: number; reason?: string }>;
    }): Promise<void> {
      const { status, message } = await rawFetch('PUT', '/v1/private/traces/feedback-scores', {
        body: {
          scores: args.scores.map((score) => ({
            id: score.traceId,
            project_name: args.projectName,
            name: score.name,
            value: score.value,
            source: 'sdk',
            ...(score.reason === undefined ? {} : { reason: score.reason }),
          })),
        },
      });
      if (status !== 204) {
        throw new Error(
          `setTraceFeedbackScores into '${args.projectName}': expected 204, got ${status}: ${message}`,
        );
      }
    },

    /**
     * `PUT /v1/private/traces/threads/feedback-scores` — the THREAD-level
     * counterpart.
     *
     * A score on a thread is not a score on any of its traces: the two live in
     * different tables and surface through different name endpoints, which is
     * exactly what makes them usable as a discriminator — a picker offering
     * thread definitions must not be offering trace ones.
     *
     * The thread must be CLOSED first (`closeThreads`); an open thread rejects
     * the write.
     */
    async setThreadFeedbackScores(args: {
      projectName: string;
      scores: Array<{ threadId: string; name: string; value: number }>;
    }): Promise<void> {
      const { status, message } = await rawFetch(
        'PUT',
        '/v1/private/traces/threads/feedback-scores',
        {
          body: {
            scores: args.scores.map((score) => ({
              thread_id: score.threadId,
              project_name: args.projectName,
              name: score.name,
              value: score.value,
              source: 'sdk',
            })),
          },
        },
      );
      if (status !== 204) {
        throw new Error(
          `setThreadFeedbackScores into '${args.projectName}': expected 204, got ${status}: ${message}`,
        );
      }
    },

    /**
     * One trace's feedback scores projected to `value_by_author` — the MAP KEY
     * each entry is stored under, and the `author` the entry itself reports.
     *
     * The two are different things, and that is the whole point. A queue-scoped
     * score is keyed `<author>_<sourceQueueId>` while a plain one is keyed
     * `<author>`, so one person who scored a trace both ways holds TWO keys and
     * one author — which is exactly what opik#9474 fixed the annotator count to
     * see (`getDistinctAnnotatorCount` now reads `entry.author` instead of
     * counting keys). A reader that returned only the keys could not state that
     * claim at all, and one that returned only the authors could not show the
     * composite key was ever produced.
     *
     * `author` and `sourceQueueId` are nullable, never defaulted: an entry the
     * server sent without an author is the regression a caller is here to
     * catch, and substituting the key's prefix for it would reproduce the old
     * behaviour inside the test.
     */
    async getTraceScoreAuthors(traceId: string): Promise<
      Array<{
        name: string;
        entries: Array<{
          key: string;
          author: string | null;
          value: number | null;
          sourceQueueId: string | null;
        }>;
      }>
    > {
      const { status, message, json } = await rawFetch('GET', `/v1/private/traces/${traceId}`);
      if (status !== 200) {
        throw new Error(`getTraceScoreAuthors: ${traceId} answered ${status}: ${message}`);
      }
      const scores = ((json as { feedback_scores?: unknown } | null)?.feedback_scores ??
        []) as Array<{ name?: unknown; value_by_author?: Record<string, unknown> }>;
      return scores.map((score) => {
        const byAuthor = score.value_by_author ?? {};
        return {
          name: String(score.name ?? ''),
          entries: Object.entries(byAuthor)
            .map(([key, raw]) => {
              const entry = (raw ?? {}) as {
                author?: unknown;
                value?: unknown;
                source_queue_id?: unknown;
              };
              const queueId = entry.source_queue_id;
              return {
                key,
                author: typeof entry.author === 'string' && entry.author !== '' ? entry.author : null,
                value: entry.value === undefined || entry.value === null ? null : Number(entry.value),
                // The backend stores a FixedString(36), so an unscoped entry
                // arrives as the empty string rather than as a missing key —
                // folded to `null` here so "no queue" is one value and not two.
                sourceQueueId:
                  typeof queueId === 'string' && queueId !== '' ? queueId : null,
              };
            })
            // Sorted by key so a caller can compare the whole collection
            // instead of hunting its own entry inside it.
            .sort((a, b) => a.key.localeCompare(b.key)),
        };
      });
    },

    /**
     * Every comment on one trace, with the user each was created by.
     *
     * `getTraceComment` answers one comment by id, which a caller only has when
     * it wrote the comment over REST itself. A comment left through a UI never
     * surfaces its id, so "the person who scored also commented" — half of what
     * makes one reviewer look like two to a key-counting annotator tally — is
     * only observable by listing.
     *
     * `createdBy` is nullable for the usual reason: a comment the server
     * returned with no author is a different answer from one by the test's own
     * user, and defaulting it would collapse them.
     */
    async listTraceComments(
      traceId: string,
    ): Promise<Array<{ id: string; text: string; createdBy: string | null }>> {
      const { status, message, json } = await rawFetch('GET', `/v1/private/traces/${traceId}`);
      if (status !== 200) {
        throw new Error(`listTraceComments: ${traceId} answered ${status}: ${message}`);
      }
      const comments = ((json as { comments?: unknown } | null)?.comments ?? []) as Array<{
        id?: unknown;
        text?: unknown;
        created_by?: unknown;
      }>;
      return comments.map((c) => ({
        id: String(c.id ?? ''),
        text: String(c.text ?? ''),
        createdBy: typeof c.created_by === 'string' && c.created_by !== '' ? c.created_by : null,
      }));
    },

    /**
     * The trace feedback score names a project has, sorted.
     *
     * This is the endpoint behind the score picker in a `trace:feedback_score`
     * alert trigger (`useTracesFeedbackScoresNames`), which is why a spec about
     * that picker reads it: an empty dropdown and a dropdown filtered wrong look
     * identical in the browser, and only one of them is a defect.
     */
    async listTraceFeedbackScoreNames(projectId: string): Promise<string[]> {
      return feedbackScoreNames('/v1/private/traces/feedback-scores/names', projectId);
    },

    /**
     * The THREAD feedback score names a project has, sorted — a different table
     * and a different endpoint from the trace names above, which is what makes
     * the two usable as a discriminator for `scoreSource`.
     */
    async listThreadFeedbackScoreNames(projectId: string): Promise<string[]> {
      return feedbackScoreNames('/v1/private/traces/threads/feedback-scores/names', projectId);
    },

    /** The span-level counterpart of `addTraceFeedbackScore`. */
    async addSpanFeedbackScore(args: {
      spanId: string;
      name: string;
      value: number;
    }): Promise<void> {
      await opik.api.spans.addSpanFeedbackScore(args.spanId, {
        body: { name: args.name, value: args.value, source: 'sdk' },
      });
    },

    /**
     * Comment on a trace or a span, returning the comment's id.
     *
     * Through `rawFetch` rather than the pinned SDK because the id has to come
     * back. `CommentServiceImpl.create` mints its own id and IGNORES any the
     * caller sends, answering 201 with the real one in `Location` — which the
     * SDK's `void` return discards. Sending an id and then reading it back
     * would 404 every time, against a comment that was created perfectly well.
     */
    async addComment(args: {
      entity: 'traces' | 'spans';
      entityId: string;
      text: string;
    }): Promise<string> {
      const { status, message, location } = await rawFetch(
        'POST',
        `/v1/private/${args.entity}/${args.entityId}/comments`,
        { body: { text: args.text } },
      );
      if (status !== 201) {
        throw new Error(
          `addComment on ${args.entity}/${args.entityId}: expected 201, got ${status}: ${message}`,
        );
      }
      const id = location?.split('/').filter(Boolean).pop();
      if (!id) {
        throw new Error(
          `addComment on ${args.entity}/${args.entityId}: 201 carried no usable Location header (got ${location ?? '<none>'})`,
        );
      }
      return id;
    },

    /**
     * Comment on a THREAD, returning the comment's id.
     *
     * Separate from `addComment` rather than a third `entity` value, because
     * the path is not the same shape: thread comments hang off
     * `POST /v1/private/traces/threads/{id}/comments`, under the TRACES
     * resource, and the `{id}` is the thread's `thread_model_id` — the UUID the
     * backend minted for the materialised thread — not the producer-chosen
     * `thread_id` string every other thread call takes. Passing the wrong one of
     * those two answers 404 (or, worse, 500 on a non-UUID), so the argument is
     * named for the id it actually wants and callers resolve it through
     * `getThread(...).threadModelId`.
     *
     * Through `rawFetch` for the reason `addComment` is: the id comes back in
     * `Location` and the server ignores any id the caller sends.
     */
    async addThreadComment(args: { threadModelId: string; text: string }): Promise<string> {
      const { status, message, location } = await rawFetch(
        'POST',
        `/v1/private/traces/threads/${args.threadModelId}/comments`,
        { body: { text: args.text } },
      );
      if (status !== 201) {
        throw new Error(
          `addThreadComment on thread model ${args.threadModelId}: expected 201, got ${status}: ${message}`,
        );
      }
      const id = location?.split('/').filter(Boolean).pop();
      if (!id) {
        throw new Error(
          `addThreadComment on thread model ${args.threadModelId}: 201 carried no usable ` +
            `Location header (got ${location ?? '<none>'})`,
        );
      }
      return id;
    },

    /**
     * Delete thread comments by id — `POST /v1/private/traces/threads/comments/delete`.
     *
     * A thread comment is the one annotation in this area that NOTHING
     * cascades. Deleting a trace fires `TraceDeletedListener`, which prunes its
     * feedback scores, its attachments, its spans and its TRACE comments, and
     * `SpanService` prunes SPAN comments the same way — but no listener
     * subscribes for the thread's side, and a thread is not an entity you can
     * delete at all: it is materialised from the traces that share a
     * `thread_id`. So a comment written against a `thread_model_id` outlives
     * every trace it was about, and a fixture that created one has to come back
     * for it.
     *
     * Answers 204, and takes the comment ids rather than the thread's — there
     * is no delete-by-entity route for these.
     */
    async deleteThreadComments(commentIds: string[]): Promise<void> {
      if (commentIds.length === 0) return;
      const { status, message } = await rawFetch(
        'POST',
        '/v1/private/traces/threads/comments/delete',
        { body: { ids: commentIds } },
      );
      if (status !== 204) {
        throw new Error(
          `deleteThreadComments(${commentIds.join(', ')}): expected 204, got ${status}: ${message}`,
        );
      }
    },

    /** One trace comment by id, or null once it is no longer readable. */
    async getTraceComment(traceId: string, commentId: string): Promise<string | null> {
      try {
        const comment = await opik.api.traces.getTraceComment(traceId, commentId);
        return comment.text ?? '';
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    /**
     * One thread comment by id, or null once it is no longer readable.
     *
     * The sibling of `getTraceComment`/`getSpanComment`, through `rawFetch`
     * because the pinned SDK has no binding for the thread route. `threadId`
     * here is the `thread_model_id` the write took, not the producer's
     * `thread_id` string — see `addThreadComment`.
     */
    async getThreadComment(threadModelId: string, commentId: string): Promise<string | null> {
      const { status, json, message } = await rawFetch(
        'GET',
        `/v1/private/traces/threads/${threadModelId}/comments/${commentId}`,
      );
      if (status === 404) return null;
      if (status !== 200) {
        throw new Error(
          `getThreadComment(${threadModelId}, ${commentId}): expected 200 or 404, got ${status}: ${message}`,
        );
      }
      const text = (json as { text?: unknown } | null)?.text;
      return typeof text === 'string' ? text : '';
    },

    /** One span comment by id, or null once it is no longer readable. */
    async getSpanComment(spanId: string, commentId: string): Promise<string | null> {
      try {
        const comment = await opik.api.spans.getSpanComment(spanId, commentId);
        return comment.text ?? '';
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    /**
     * A trace's rolled-up estimated cost — the number the trace panel's stats
     * row renders, aggregated server-side over the trace's spans.
     *
     * Null on 404 like `getTrace`, and null (not 0) when the trace carries no
     * cost at all: a trace whose spans were all priced at zero and a trace the
     * aggregate never reached are different answers.
     */
    async getTraceCost(traceId: string): Promise<number | null> {
      try {
        const t = await opik.api.traces.getTraceById(traceId);
        return t.totalEstimatedCost ?? null;
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    /**
     * `GET /v1/private/traces/{id}`, read for every aggregate that is JOINED
     * onto the trace rather than stored on its row — see {@link TraceAggregates}.
     *
     * Raw-fetched rather than taken through the typed client, which is what
     * `getTraceCost` and `getTracePayload` above do. Two reasons, and both are
     * about the subject: the pinned SDK model does not carry
     * `guardrails_validations` or `span_feedback_scores` at all, so a caller
     * could not even ask about two of the nine joins; and the typed mapping
     * defaults absent fields, which is precisely the distinction a scoping
     * assertion rests on (a project whose trace carries NO comment, versus one
     * whose comment leaked in from elsewhere).
     *
     * Null on 404 like `getTrace`, so a caller can poll a freshly-written trace
     * into existence instead of treating the gap between the 201 and the row
     * being queryable as a failure. `withRateLimitRetry` because the by-id read
     * shares the traces bucket with every other spec's listing on a shared
     * cloud workspace, and most callers wrap this in an `expect.poll`, which
     * does not swallow a throw.
     */
    async readTraceAggregatesById(traceId: string): Promise<TraceAggregates | null> {
      const result = await withRateLimitRetry(
        async () => {
          const r = await rawFetch('GET', `/v1/private/traces/${traceId}`);
          if (r.status !== 200 && r.status !== 404) {
            throw new Error(
              `readTraceAggregatesById(${traceId}): expected 200 or 404, got ${r.status}: ${r.message}`,
            );
          }
          return r;
        },
        [2_000, 5_000, 10_000, 20_000, 30_000],
      );
      if (result.status === 404) return null;
      return toTraceAggregates(result.json, `readTraceAggregatesById(${traceId})`);
    },

    /**
     * The same aggregates for one trace id, read from the PROJECT-SCOPED
     * listing (`GET /v1/private/traces?project_id=…`) instead of by id.
     *
     * The other half of a scoping question, and not a cheaper route to the same
     * answer. `GET /traces/{id}` resolves ONE project for an id that may live in
     * several (the highest `project_id`), so it can only ever describe one of
     * them; the listing is bounded to the project asked for and is the only read
     * that can say what each project holds on its own. A spec that asserted the
     * by-id answer alone could not tell a correctly-scoped join from one that
     * had quietly stopped aggregating at all.
     *
     * Returns the envelope's `total` beside the row, because the count is part
     * of the answer: a project that holds the shared id once and a project whose
     * listing has started returning a second copy of it are different states,
     * and a reader that only looked up its own row would not see the second.
     * `trace` is null when the project's listing does not carry the id, which is
     * itself an assertable fact rather than an error.
     */
    async findTraceAggregatesInProject(args: {
      projectId: string;
      traceId: string;
      size?: number;
    }): Promise<{ total: number; trace: TraceAggregates | null }> {
      const { json } = await withRateLimitRetry(
        async () => {
          const r = await rawFetch('GET', '/v1/private/traces', {
            query: new URLSearchParams({
              project_id: args.projectId,
              page: '1',
              size: String(args.size ?? 100),
            }),
          });
          if (r.status !== 200) {
            throw new Error(
              `findTraceAggregatesInProject(${args.projectId}): expected 200, got ${r.status}: ${r.message}`,
            );
          }
          return r;
        },
        [2_000, 5_000, 10_000, 20_000, 30_000],
      );
      const page = json as { total?: number; content?: unknown[] };
      if (typeof page.total !== 'number') {
        throw new Error(
          `findTraceAggregatesInProject(${args.projectId}): 200 response carried no numeric ` +
            "'total' — the envelope is where a duplicated row shows up, so it cannot be assumed.",
        );
      }
      const rows = (page.content ?? []).map((row, index) =>
        toTraceAggregates(row, `findTraceAggregatesInProject(${args.projectId}).content[${index}]`),
      );
      const matches = rows.filter((row) => row.id === args.traceId);
      if (matches.length > 1) {
        throw new Error(
          `findTraceAggregatesInProject(${args.projectId}): the listing returned ` +
            `${matches.length} rows for trace ${args.traceId} — a by-id lookup cannot ` +
            'pick one of them, and silently taking the first would hide the duplication.',
        );
      }
      return { total: page.total, trace: matches[0] ?? null };
    },

    /**
     * `PATCH /v1/private/traces/{id}` carrying tags and nothing else — the
     * update path's smallest possible partial write.
     *
     * Scoped by `projectName` because a bare id-only update falls back to the
     * Default Project, which would silently update nothing in a fixture's own
     * project.
     */
    async updateTraceTags(args: {
      traceId: string;
      projectName: string;
      tags: string[];
    }): Promise<void> {
      await opik.api.traces.updateTrace(args.traceId, {
        body: { projectName: args.projectName, tags: args.tags },
      });
    },

    /**
     * `PATCH /v1/private/traces/{id}` carrying a new `output` and, crucially,
     * NO `source`.
     *
     * The omission is the subject, not a convenience. An update is persisted as
     * a partial insert that merges over the stored row, and the merge keeps the
     * old source only while the incoming one is not `'unknown'` — which is
     * exactly what an absent `source` now binds as (opik#8514). So a caller has
     * to be able to send an update that a real SDK would send, i.e. one that
     * mentions `output` and nothing about provenance.
     *
     * `output` rather than tags because `updateTraceTags` above already covers
     * the tags-only shape, and because a caller needs an update whose effect it
     * can see: "the source survived" is only meaningful next to proof that the
     * update landed at all.
     *
     * Scoped by `projectName` for the reason `updateTraceTags` gives — a bare
     * id-only update falls back to the Default Project.
     */
    async updateTraceOutput(args: {
      traceId: string;
      projectName: string;
      output: Record<string, unknown>;
    }): Promise<void> {
      await opik.api.traces.updateTrace(args.traceId, {
        body: { projectName: args.projectName, output: args.output },
      });
    },

    /**
     * `PATCH /v1/private/traces/{id}` rewriting BOTH payload columns at once.
     *
     * Separate from `updateTraceOutput` above, and the pairing is the point. A
     * trace update is persisted as a partial insert that merges over the stored
     * row on read, but the thread search clause does not read the merged row:
     * opik#9264 moved the `ilike` outside `FINAL`, behind a key-only
     * `(id, max(last_updated_at))` pass, so the term is matched against the
     * RAW latest version of each trace. An update that mentioned one column
     * would leave the other absent from that row, and "the search reads the
     * latest version" and "the search lost a column" would be indistinguishable
     * from the answer. Sending both means the newest version is a complete
     * payload, so the only variable left is which version was read.
     *
     * Both are optional so a caller can still send one on purpose; at least one
     * is required, because a PATCH carrying neither writes a new version with
     * no payload at all — which would look exactly like the search having gone
     * wrong.
     *
     * Scoped by `projectName` for the reason `updateTraceTags` gives — a bare
     * id-only update falls back to the Default Project.
     */
    async updateTracePayload(args: {
      traceId: string;
      projectName: string;
      input?: Record<string, unknown>;
      output?: Record<string, unknown>;
    }): Promise<void> {
      if (args.input === undefined && args.output === undefined) {
        throw new Error(
          'updateTracePayload: give at least one of input/output — a PATCH carrying ' +
            'neither writes a payload-less version of the trace',
        );
      }
      await opik.api.traces.updateTrace(args.traceId, {
        body: {
          projectName: args.projectName,
          ...(args.input === undefined ? {} : { input: args.input }),
          ...(args.output === undefined ? {} : { output: args.output }),
        },
      });
    },

    /**
     * `PATCH /v1/private/traces/{id}` carrying a `thread_id` and nothing else.
     *
     * The subject of opik#8529. Before it, only the trace CREATE path published
     * the event that materialises a `trace_threads` row, so a thread first named
     * by an update existed in `traces` and nowhere else — and the Threads list
     * inner-joins `trace_threads` whenever a time range is set, which is how the
     * thread went missing from the filtered list while direct-open still
     * resolved it. Setting the id through an update is therefore not one way of
     * reaching this path, it is the only one.
     *
     * Scoped by `projectName` for the reason `updateTraceTags` gives: a bare
     * id-only update falls back to the Default Project.
     */
    async updateTraceThreadId(args: {
      traceId: string;
      projectName: string;
      threadId: string;
    }): Promise<void> {
      await opik.api.traces.updateTrace(args.traceId, {
        body: { projectName: args.projectName, threadId: args.threadId },
      });
    },

    async deleteTraces(ids: string[]): Promise<void> {
      await opik.api.traces.deleteTraces({ ids });
    },

    async pollTraceForFeedbackScore(
      traceId: string,
      scoreName: string,
      opts: PollFeedbackScoreOpts = {},
    ): Promise<FeedbackScoreRef> {
      return pollTraceForFeedbackScore(localGetTrace, traceId, scoreName, opts);
    },

    /** One span by id, or null while it is not yet readable. */
    async getSpan(spanId: string): Promise<SpanDetail | null> {
      return localGetSpan(spanId);
    },

    async pollSpanForFeedbackScore(
      spanId: string,
      scoreName: string,
      opts: PollFeedbackScoreOpts = {},
    ): Promise<FeedbackScoreRef> {
      return pollSpanForFeedbackScore(localGetSpan, spanId, scoreName, opts);
    },

    async waitForTraceScoresSettled(
      traceId: string,
      opts: WaitForScoresSettledOpts = {},
    ): Promise<TraceDetail> {
      return waitForTraceScoresSettled(localGetTrace, traceId, opts);
    },

    async listAutomationRulesForProject(projectId: string): Promise<AutomationRuleRef[]> {
      const page = await opik.api.automationRuleEvaluators.findEvaluators({
        projectId,
        size: 500,
      });
      const content = page.content ?? [];
      return content.map((r) => ({
        id: String(r.id),
        name: r.name,
        projectIds: (r.projects ?? []).map((p) => String(p.projectId)),
        enabled: r.enabled ?? true,
        samplingRate: requireSamplingRate(r.samplingRate, r.name),
      }));
    },

    /**
     * Create an online-evaluation rule and return its id.
     *
     * Goes through `rawFetch` rather than the pinned SDK for two reasons the
     * specs depend on:
     *   - `triggerScope` does not exist on any SDK evaluator shape (see
     *     `AutomationRuleDetail`), and a rule that must fire on experiment /
     *     playground traces cannot be built without it.
     *   - creation answers 201 with an empty body, so the id only exists in the
     *     `Location` header, which the SDK's `void` return discards.
     *
     * The id is parsed from `Location` rather than recovered by listing the
     * project's rules by name: a name lookup would silently pick up a rule left
     * behind by an earlier run under the same namespace.
     */
    async createAutomationRule(args: CreatePythonRuleArgs): Promise<string> {
      // The thread-scope shape is not the trace/span one with a different
      // discriminator: `TraceThreadUserDefinedMetricPythonCode` carries `metric`
      // and nothing else, because a thread metric is handed the whole
      // conversation positionally instead of an argument map. The write model
      // ignores unknown properties, so sending `arguments` anyway would be
      // accepted and silently dropped — which reads, from the spec, exactly like
      // a mapping that worked.
      const isThreadScope = args.type === 'trace_thread_user_defined_metric_python';
      const { status, message, location } = await rawFetch(
        'POST',
        '/v1/private/automations/evaluators/',
        {
          body: {
            type: args.type ?? 'user_defined_metric_python',
            action: 'evaluator',
            name: args.name,
            project_ids: [args.projectId],
            sampling_rate: args.samplingRate,
            enabled: args.enabled ?? true,
            ...(args.triggerScope ? { trigger_scope: args.triggerScope } : {}),
            // `filters` is nullable on the write model, and a rule seeded with
            // `[]` is a different starting state from one seeded with the field
            // absent — so the caller's distinction is passed through rather than
            // collapsed. Keyed on `undefined`, not on length: testing `?.length`
            // would send an explicit `[]` as an omission and make the two
            // starting states the one thing this comment says they are not.
            ...(args.filters !== undefined ? { filters: args.filters } : {}),
            code: isThreadScope
              ? { metric: args.metric }
              : { metric: args.metric, arguments: args.arguments },
          },
        },
      );
      if (status !== 201) {
        throw new Error(
          `createAutomationRule: expected 201 for '${args.name}', got ${status}: ${message}`,
        );
      }
      const id = location?.split('/').filter(Boolean).pop();
      if (!id) {
        throw new Error(
          `createAutomationRule: 201 for '${args.name}' carried no usable Location header ` +
            `(got '${location}') — cannot address the rule.`,
        );
      }
      return id;
    },

    /**
     * Create an LLM-as-judge rule and return its id.
     *
     * Separate from `createAutomationRule` (which only builds
     * `user_defined_metric_python` rules) because the judge shape is what these
     * specs are about: the message `content` / `content_array` split, which the
     * python shape has no equivalent of.
     *
     * `rawFetch` again, for the same two reasons as the python creator: the
     * pinned SDK has no `trigger_scope`, and creation answers 201 with an empty
     * body so the id only exists in the `Location` header.
     *
     * No provider key is required — the backend validates neither the model name
     * nor its availability at create time, so a rule can be seeded on a
     * workspace with no LLM provider configured. It simply never scores, which
     * is what the listing / read-back specs want.
     */
    async createLlmJudgeRule(args: {
      projectId: string;
      name: string;
      messages: JudgeMessageWrite[];
      /** Fraction in [0, 1], the backend's own units — not the dialog's percentage. */
      samplingRate?: number;
      /** Provider model identifier, e.g. `gpt-4o`. */
      model?: string;
      /**
       * Which trace sources the judge fires on. Omitted from the request when
       * not given, which leaves the server's own `production` default — so a
       * caller that needs a judge on experiment or Playground traces has to say
       * so, exactly as `createAutomationRule` requires. Not expressible on the
       * pinned SDK's evaluator shapes at all, which is one of the two reasons
       * this creator goes through `rawFetch`.
       */
      triggerScope?: 'production' | 'experiment' | 'both';
      /** `score()` variable name -> extraction path (e.g. `output.output`). */
      variables?: Record<string, string>;
      /**
       * Name of the single output-schema entry. Deliberately NOT defaulted to
       * the rule name: rule names carry the run namespace and can approach the
       * 150-char column bound, while a score name is a short human label, and
       * the edit dialog renders it as one.
       *
       * Ignored when `schema` is given explicitly.
       */
      scoreName?: string;
      temperature?: number;
      /**
       * The model block's free-form slot (`thinking`, and anything else a
       * caller persists alongside it). Omitted from the request entirely when
       * not given, rather than sent as `null`: the round-trip specs assert that
       * the value the caller chose is the value that comes back, so the two
       * cases have to stay distinguishable.
       */
      customParameters?: Record<string, unknown> | null;
      /**
       * The whole output schema, for a caller that needs more than the single
       * INTEGER entry `scoreName` builds — a BOOLEAN judge, or several scores.
       */
      schema?: Array<{ name: string; type: JudgeOutputSchemaType; description: string }>;
      enabled?: boolean;
      /**
       * Per-evaluation spending cap in USD, the panel's "Cost limit (USD)".
       * Omitted from the request when not given rather than sent as `null`: the
       * server drops the key from the read-back of a rule with no limit, so
       * "never set" and "explicitly cleared" are the same stored state and a
       * seed must be able to produce either side of it.
       */
      maxCostUsd?: number;
    }): Promise<string> {
      const scoreName = args.scoreName ?? 'Accuracy';
      const { status, message, location } = await rawFetch(
        'POST',
        '/v1/private/automations/evaluators/',
        {
          body: {
            type: 'llm_as_judge',
            action: 'evaluator',
            name: args.name,
            project_ids: [args.projectId],
            sampling_rate: args.samplingRate ?? 1,
            enabled: args.enabled ?? true,
            ...(args.triggerScope ? { trigger_scope: args.triggerScope } : {}),
            code: {
              model: {
                name: args.model ?? 'gpt-4o',
                temperature: args.temperature ?? 0,
                ...(args.customParameters === undefined
                  ? {}
                  : { custom_parameters: args.customParameters }),
              },
              messages: args.messages.map((m) => ({
                role: m.role,
                ...(m.content === undefined ? {} : { content: m.content }),
                ...(m.contentArray === undefined ? {} : { content_array: m.contentArray }),
              })),
              variables: args.variables ?? { output: 'output.output' },
              schema: args.schema ?? [
                {
                  name: scoreName,
                  type: 'INTEGER',
                  description: 'Score assigned by the judge.',
                },
              ],
              ...(args.maxCostUsd === undefined ? {} : { max_cost_usd: args.maxCostUsd }),
            },
          },
        },
      );
      if (status !== 201) {
        throw new Error(
          `createLlmJudgeRule: expected 201 for '${args.name}', got ${status}: ${message}`,
        );
      }
      const id = location?.split('/').filter(Boolean).pop();
      if (!id) {
        throw new Error(
          `createLlmJudgeRule: 201 for '${args.name}' carried no usable Location header ` +
            `(got '${location}') — cannot address the rule.`,
        );
      }
      return id;
    },

    /**
     * Create a DECISION-MODEL rule, and hand back the status and the server's
     * message instead of throwing on a non-201.
     *
     * A sibling of `createLlmJudgeRule` rather than an option on it, for two
     * reasons that pull in the same direction:
     *
     *   - The raw return IS the contract here. Since opik#9857
     *     `DecisionModelRuleValidator` refuses an ENABLED rule on a Jev model
     *     the workspace's OpenRouter region does not serve, with a 400 whose
     *     message is what the spec asserts — a throwing creator turns both the
     *     status and the text into an `Error` string a caller has to parse back
     *     out.
     *   - The body is a different shape. A decisions rule carries `api:
     *     "decisions"` on its model, no temperature and no spend budget, and
     *     every score must be BOOLEAN; `createLlmJudgeRule`'s INTEGER default
     *     schema is refused outright by the same validator, so the two cannot
     *     share a default.
     *
     * The caller gets the `Location` header on a 201 (creation answers with an
     * empty body, so it is the only place the id appears) and `null` on a
     * refusal — which is itself worth asserting: a refused create must not
     * report a created resource.
     */
    async createDecisionModelRuleRaw(args: {
      projectId: string;
      name: string;
      /**
       * Decision model id, e.g. `typesafe/jev-1.13`.
       *
       * Always saved with `api: "decisions"` on the model block, because that
       * is what the editor saves: a model its provider also serves over chat
       * (`gpt-6-luna`) only resolves as a decisions rule when the rule asks for
       * it, and `DecisionModels.isDecisionsRule` is what reads it.
       */
      model: string;
      /** The yes/no question the decision model answers about the text. */
      question: string;
      /** Name of the single BOOLEAN score the rule declares. */
      scoreName: string;
      enabled: boolean;
      /** Fraction in [0, 1], the backend's own units — not the dialog's percentage. */
      samplingRate?: number;
    }): Promise<RawApiResult> {
      const { status, message, location } = await rawFetch(
        'POST',
        '/v1/private/automations/evaluators/',
        {
          body: {
            type: 'llm_as_judge',
            action: 'evaluator',
            name: args.name,
            project_ids: [args.projectId],
            sampling_rate: args.samplingRate ?? 1,
            enabled: args.enabled,
            code: {
              model: { name: args.model, api: 'decisions' },
              // Exactly one user message, text only: anything else is a
              // different 400 from the same validator, which would read as the
              // region refusal this exists to assert.
              messages: [{ role: 'USER', content: `${args.question} {{output}}` }],
              variables: { output: 'output.output' },
              schema: [
                { name: args.scoreName, type: 'BOOLEAN', description: args.question },
              ],
            },
          },
        },
      );
      return { status, message, location };
    },

    /**
     * Create a THREAD-scope LLM-as-judge rule and return its id.
     *
     * A sibling of `createLlmJudgeRule` rather than a flag on it: the two are
     * the same `code` shape but not the same contract. A trace-scope judge
     * binds `variables` to fields of one trace; a thread-scope judge is handed
     * the rendered conversation under the scorer's own `{{context}}` and takes
     * no `variables` at all, so one builder would carry a field that is
     * meaningless in half its calls.
     *
     * Raw REST for the same two reasons as its siblings: creation answers 201
     * with an empty body, so the id exists only in the `Location` header that
     * the pinned SDK's `void` return discards, and reading the id back by name
     * would silently pick up a rule an earlier run left under the same
     * namespace.
     */
    async createTraceThreadLlmAsJudgeRule(args: {
      projectId: string;
      name: string;
      /** Fraction in [0, 1], the backend's own units — not the dialog's percentage. */
      samplingRate: number;
      /** Fully-qualified model id, e.g. `custom-llm/<providerName>/<modelName>`. */
      model: string;
      /** Score name the judge's output schema declares, and the score it would write. */
      scoreName: string;
      enabled?: boolean;
    }): Promise<string> {
      const { status, message, location } = await rawFetch(
        'POST',
        '/v1/private/automations/evaluators/',
        {
          body: {
            type: 'trace_thread_llm_as_judge',
            action: 'evaluator',
            name: args.name,
            project_ids: [args.projectId],
            sampling_rate: args.samplingRate,
            enabled: args.enabled ?? true,
            code: {
              model: { name: args.model, temperature: 0 },
              // `{{context}}` is the thread scorer's own variable for the
              // rendered conversation — the judge has to reference it or the
              // rule would be evaluating an empty prompt.
              messages: [
                {
                  role: 'USER',
                  content: `Rate this conversation from 0 to 1: {{context}}`,
                },
              ],
              schema: [
                { name: args.scoreName, type: 'DOUBLE', description: 'thread score' },
              ],
            },
          },
        },
      );
      if (status !== 201) {
        throw new Error(
          `createTraceThreadLlmAsJudgeRule: expected 201 for '${args.name}', got ${status}: ${message}`,
        );
      }
      const id = location?.split('/').filter(Boolean).pop();
      if (!id) {
        throw new Error(
          `createTraceThreadLlmAsJudgeRule: 201 for '${args.name}' carried no usable Location ` +
            `header (got '${location}') — cannot address the rule.`,
        );
      }
      return id;
    },

    /**
     * The `code.model` block of an `llm_as_judge` rule.
     *
     * Throws rather than returning a partial shape when the rule is not an
     * llm-judge or carries no model: a caller reading this is asserting on what
     * the model block holds, and an `undefined` threaded into that assertion
     * would read as "the value changed" when the truth is "the rule is not the
     * one you think". `custom_parameters` is the one field allowed to be
     * absent, and it is normalised to `null` — the API's own "nothing set" —
     * but a present value that is not an object throws rather than being cast,
     * because the backend types it as a bare `JsonNode`.
     */
    /**
     * Write one judge rule verbatim, reporting the status and message instead
     * of throwing on them.
     *
     * The counterpart of `createLlmJudgeRule` for the rejection side of
     * `DecisionModelRuleValidator` (opik#9357): a caller there is asserting the
     * 400 AND its message, so a helper that threw on a non-201 would turn the
     * answer under test into a thrown error, and one that filled in defaults
     * could not express the payloads being refused — see `JudgeRuleWrite`.
     *
     * `location` is returned with the status so an accepted rule can be read
     * back and deleted: the create answers 201 with an empty body, and the id
     * exists nowhere else.
     */
    async writeJudgeRuleStatus(
      args: JudgeRuleWrite,
    ): Promise<RawApiResult & { ruleId: string | null }> {
      const { status, message, location } = await rawFetch(
        'POST',
        '/v1/private/automations/evaluators/',
        {
          body: {
            type: args.type,
            action: 'evaluator',
            name: args.name,
            project_ids: [args.projectId],
            sampling_rate: args.samplingRate ?? 1,
            enabled: args.enabled ?? false,
            code: {
              model: {
                name: args.model.name,
                ...(args.model.temperature === undefined
                  ? {}
                  : { temperature: args.model.temperature }),
                ...(args.model.api === undefined ? {} : { api: args.model.api }),
              },
              messages: args.messages.map((m) => ({ role: m.role, content: m.content })),
              ...(args.variables === undefined ? {} : { variables: args.variables }),
              schema: args.schema,
              ...(args.maxCostUsd === undefined ? {} : { max_cost_usd: args.maxCostUsd }),
            },
          },
        },
      );
      const ruleId = location?.split('/').filter(Boolean).pop() ?? null;
      return { status, message, location, ruleId: status === 201 ? ruleId : null };
    },

    /**
     * The `api` one judge rule's model block carries, with ABSENT reported as
     * `undefined` rather than normalised away.
     *
     * Its own reader rather than a field on `LlmJudgeModelRef` because the
     * question is about absence: a decisions-only model resolves to the
     * Decisions API carrying no `api` key, so "reads back as decisions" and
     * "reads back absent" are both correct answers for different models, and a
     * shape that defaulted either way would make one of them unobservable.
     *
     * Throws when the key is present but is not a string the enum declares — a
     * value this suite cannot name is a response it cannot assert on, not a
     * missing one.
     */
    async getLlmJudgeModelApi(ruleId: string): Promise<JudgeModelApi | undefined> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/automations/evaluators/${ruleId}`,
      );
      if (status !== 200) {
        throw new Error(`getLlmJudgeModelApi: ${ruleId} answered ${status}: ${message}`);
      }
      const model = (json as { code?: { model?: { api?: unknown } } } | null)?.code?.model;
      if (model === undefined) {
        throw new Error(`getLlmJudgeModelApi: ${ruleId} returned no code.model`);
      }
      if (model.api === undefined || model.api === null) return undefined;
      if (model.api !== 'decisions') {
        throw new Error(
          `getLlmJudgeModelApi: ${ruleId} returned code.model.api as ` +
            `${JSON.stringify(model.api)}, which is not a value LlmAsJudgeModelApi declares`,
        );
      }
      return 'decisions';
    },

    /**
     * The `type` of every score an `llm_as_judge` rule declares, in order.
     *
     * A sibling of `getLlmJudgeModel` and `getLlmJudgeMessages` rather than a
     * field on `AutomationRuleDetail`, for the same reason those exist: the
     * judge shape is specific to one rule type, and widening the shared detail
     * type with fields only one type carries would make every other caller
     * handle a `null` it can never see.
     *
     * The types are returned rather than the whole schema because what a caller
     * asks of them is a set membership — a decisions model answers yes/no, so
     * every entry must be BOOLEAN, and a widened schema is the regression.
     * Throws rather than returning `[]` when the schema is missing: a rule with
     * no scores at all is a different failure and must not read as "no
     * non-BOOLEAN types found".
     */
    async getLlmJudgeScoreTypes(ruleId: string): Promise<string[]> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/automations/evaluators/${ruleId}`,
      );
      if (status !== 200) {
        throw new Error(`getLlmJudgeScoreTypes: ${ruleId} answered ${status}: ${message}`);
      }
      const rule = json as { type?: string; code?: { schema?: unknown } };
      if (rule.type !== 'llm_as_judge') {
        throw new Error(
          `getLlmJudgeScoreTypes: ${ruleId} is type '${rule.type}', not 'llm_as_judge'`,
        );
      }
      const schema = rule.code?.schema;
      if (!Array.isArray(schema) || schema.length === 0) {
        throw new Error(
          `getLlmJudgeScoreTypes: ${ruleId} returned no code.schema entries: ` +
            JSON.stringify(rule.code).slice(0, 300),
        );
      }
      return schema.map((entry) => String((entry as { type?: unknown }).type ?? ''));
    },

    async getLlmJudgeModel(ruleId: string): Promise<LlmJudgeModelRef> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/automations/evaluators/${ruleId}`,
      );
      if (status !== 200) {
        throw new Error(`getLlmJudgeModel: ${ruleId} answered ${status}: ${message}`);
      }
      const rule = json as {
        type?: string;
        code?: {
          model?: {
            name?: string;
            temperature?: number;
            custom_parameters?: unknown;
          };
        };
      };
      if (rule.type !== 'llm_as_judge') {
        throw new Error(
          `getLlmJudgeModel: ${ruleId} is type '${rule.type}', not 'llm_as_judge'`,
        );
      }
      const model = rule.code?.model;
      if (!model || typeof model.name !== 'string') {
        throw new Error(`getLlmJudgeModel: ${ruleId} returned no code.model.name`);
      }
      // `LlmAsJudgeModelParameters.customParameters` is a bare `JsonNode`, so
      // an array or a scalar is representable even though the product only
      // ever writes an object there. Checked rather than cast, so the
      // `Record` on LlmJudgeModelRef is an invariant a caller can rely on
      // instead of a claim about a shape nothing verified.
      const raw = model.custom_parameters;
      if (raw !== undefined && raw !== null && (typeof raw !== 'object' || Array.isArray(raw))) {
        throw new Error(
          `getLlmJudgeModel: ${ruleId} returned code.model.custom_parameters as ` +
            `${Array.isArray(raw) ? 'an array' : typeof raw}, not an object`,
        );
      }
      return {
        name: model.name,
        temperature: typeof model.temperature === 'number' ? model.temperature : null,
        customParameters: (raw as Record<string, unknown> | null | undefined) ?? null,
      };
    },

    /**
     * One page of the evaluators listing, reporting the HTTP status rather than
     * throwing on it.
     *
     * `projectId` omitted issues the workspace-wide listing — the same read the
     * online-scoring sampler's `findAll()` performs, and the one that a single
     * unreadable rule used to take down for every project at once.
     *
     * `size` defaults to 100 rather than the endpoint's own 10: a spec that
     * seeds n rules and then reads a silently-truncated first page would assert
     * against a subset without noticing.
     */
    async findAutomationRuleEvaluatorsPage(
      opts: { projectId?: string; page?: number; size?: number } = {},
    ): Promise<AutomationRuleEvaluatorPageRef> {
      const query = new URLSearchParams();
      if (opts.projectId) query.set('project_id', opts.projectId);
      query.set('page', String(opts.page ?? 1));
      query.set('size', String(opts.size ?? 100));

      const { status, message, json } = await rawFetch(
        'GET',
        '/v1/private/automations/evaluators/',
        { query },
      );
      // A non-200 is a legitimate result here, not an error to translate: the
      // caller asserts on it. Only the shape of a 200 is trusted. The message
      // rides along so the assertion that fails can name the server's reason
      // rather than just the number it did not want.
      if (status !== 200) return { status, total: 0, names: [], message };

      const page = json as { total?: number; content?: Array<{ name?: string }> };
      const content = page.content ?? [];
      if (typeof page.total !== 'number') {
        throw new Error(
          `findAutomationRuleEvaluatorsPage: 200 response carried no 'total' — ` +
            `cannot assert the listing is complete.`,
        );
      }
      return {
        status,
        total: page.total,
        names: content.map((r) => String(r.name ?? '')),
        message: null,
      };
    },

    /**
     * The status `GET /v1/private/automations/evaluators/{id}` answers, without
     * throwing on it.
     *
     * For the by-id counterpart of the listing above: a rule family the
     * evaluators API does not serve must come back as a clean 404, not as a 500
     * raised from a mapper that met a row shape it cannot read.
     */
    async automationRuleEvaluatorStatus(id: string): Promise<RawApiResult> {
      const { status, message } = await rawFetch(
        'GET',
        `/v1/private/automations/evaluators/${id}`,
      );
      return { status, message };
    },

    /**
     * The judge messages of one rule, as the read-back mapper produces them.
     *
     * This is the surface OPIK-8250 broke: the mapper infers the stored shape
     * from the content string, so a prose prompt that happens to open with `[`
     * has to come back as `content`, and a genuine multimodal array has to come
     * back as `contentArray`. Both fields are surfaced verbatim so a spec can
     * assert which one the server chose.
     */
    async getLlmJudgeMessages(ruleId: string): Promise<JudgeMessageRef[]> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/automations/evaluators/${ruleId}`,
      );
      if (status !== 200) {
        throw new Error(`getLlmJudgeMessages: ${ruleId} answered ${status}: ${message}`);
      }
      const rule = json as { code?: { messages?: unknown } };
      const messages = rule.code?.messages;
      if (!Array.isArray(messages)) {
        throw new Error(
          `getLlmJudgeMessages: ${ruleId} returned no code.messages — not a judge rule?`,
        );
      }
      return messages.map((raw) => {
        const m = raw as {
          role?: string;
          content?: string | null;
          content_array?: Array<{
            type?: string;
            text?: string | null;
            image_url?: { url?: string; detail?: string | null } | null;
          }> | null;
        };
        return {
          role: String(m.role ?? ''),
          content: m.content ?? null,
          contentArray:
            m.content_array?.map((part) => ({
              type: String(part.type ?? ''),
              text: part.text ?? null,
              imageUrl: part.image_url
                ? { url: String(part.image_url.url ?? ''), detail: part.image_url.detail ?? null }
                : null,
            })) ?? null,
        };
      });
    },

    /**
     * The whole stored body of one `llm_as_judge` rule, `code` verbatim.
     *
     * For the questions that are about the body as a WHOLE rather than about
     * one field of it — chiefly "is this clone the same evaluator as its
     * source". Comparing two of these catches a key the frontend forgot to
     * carry over even when no spec thought to name that key, which is the
     * failure a field-by-field assertion is structurally unable to see.
     *
     * The rule type is checked rather than assumed: a python rule also answers
     * 200 here and also has a `code`, and deep-comparing two of THOSE would
     * pass while asserting nothing about the judge body this exists to read.
     */
    async getLlmJudgeRuleBody(ruleId: string): Promise<LlmJudgeRuleBodyRef> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/automations/evaluators/${ruleId}`,
      );
      if (status !== 200) {
        throw new Error(`getLlmJudgeRuleBody: ${ruleId} answered ${status}: ${message}`);
      }
      const rule = json as {
        id?: string;
        name?: string;
        enabled?: boolean;
        sampling_rate?: number;
        trigger_scope?: string;
        type?: string;
        code?: unknown;
      };
      if (rule.type !== 'llm_as_judge') {
        throw new Error(
          `getLlmJudgeRuleBody: ${ruleId} is type '${rule.type}', not 'llm_as_judge'`,
        );
      }
      // Same reasoning as `getAutomationRule`: defaulting an absent rate or
      // scope would present as the server's own default, which is the value a
      // caller here is trying to prove was carried over rather than re-derived.
      if (typeof rule.sampling_rate !== 'number' || Number.isNaN(rule.sampling_rate)) {
        throw new Error(`getLlmJudgeRuleBody: ${ruleId} returned no sampling_rate`);
      }
      if (typeof rule.trigger_scope !== 'string') {
        throw new Error(`getLlmJudgeRuleBody: ${ruleId} returned no trigger_scope`);
      }
      if (typeof rule.name !== 'string') {
        throw new Error(`getLlmJudgeRuleBody: ${ruleId} returned no name`);
      }
      if (!rule.code || typeof rule.code !== 'object' || Array.isArray(rule.code)) {
        throw new Error(
          `getLlmJudgeRuleBody: ${ruleId} returned code as ` +
            `${Array.isArray(rule.code) ? 'an array' : typeof rule.code}, not an object`,
        );
      }
      return {
        id: String(rule.id ?? ruleId),
        name: rule.name,
        enabled: rule.enabled ?? true,
        samplingRate: rule.sampling_rate,
        triggerScope: rule.trigger_scope,
        code: rule.code as Record<string, unknown>,
      };
    },

    /**
     * Read a rule and write back exactly what was read — the edit dialog's own
     * save shape, with nothing edited.
     *
     * This is the round trip that turned OPIK-8250's read bug into permanent
     * data loss: a truncated read fed straight back into a save persisted the
     * truncation, so the prompt the user typed was gone even after the read was
     * fixed. Echoing the server's own `code` verbatim is the point — building a
     * fresh payload here would test this client's serializer instead.
     *
     * "Exactly what was read" is meant literally, and two fields make that
     * harder than it looks:
     *
     *   - `filters` is `@JsonIgnore` on the evaluator base class but re-exposed
     *     by each concrete subtype under `@JsonView({Public, Write})`, so it is
     *     both returned by this GET and accepted by this PATCH. Omitting it
     *     hands the update constructor a null and silently clears a filtered
     *     rule's filters — a "no-op" that is not one.
     *   - the write side wants `project_ids`, which the public read does NOT
     *     return (it is `@JsonView(Write)`); the public read returns `projects`,
     *     a sorted set of `{project_id, project_name}`. Echoing the caller's one
     *     project id instead would detach a multi-project rule from every other
     *     project it targets, because the PATCH replaces the association set
     *     rather than adding to it.
     *
     * So both are derived from the read-back, and `projectId` is only the
     * fallback for a response that carried no `projects`.
     */
    async resaveAutomationRuleFromReadBack(ruleId: string, projectId: string): Promise<void> {
      const { status, message } = await patchRuleFromReadBack(ruleId, projectId);
      if (status !== 204) {
        throw new Error(
          `resaveAutomationRuleFromReadBack: PATCH ${ruleId} expected 204, got ${status}: ${message}`,
        );
      }
    },

    /**
     * Flip one rule's `enabled` flag through the same read-and-echo save, and
     * hand back the status instead of throwing on it.
     *
     * The raw return is the whole point, and it is why this is not
     * `resaveAutomationRuleFromReadBack` with a flag: since opik#9857 an UPDATE
     * runs `DecisionModelRuleValidator` too, so enabling a decision-model rule
     * the workspace's OpenRouter region does not serve is a 400 whose message
     * is the assertion. A validator that only guarded the create would let a
     * rule reach the scorer by the back door, and a helper that threw on the
     * refusal could not tell that apart from a broken save.
     *
     * Everything else about the payload is deliberately the no-op save (see
     * {@link resaveAutomationRuleFromReadBack}): only `enabled` differs from
     * what the server returned, so a refusal can only be about the flag.
     */
    async setAutomationRuleEnabledRaw(
      ruleId: string,
      projectId: string,
      enabled: boolean,
    ): Promise<RawApiResult> {
      const { status, message } = await patchRuleFromReadBack(ruleId, projectId, { enabled });
      return { status, message };
    },

    /** One rule by id, including the `triggerScope` the pinned SDK cannot see. */
    async getAutomationRule(ruleId: string): Promise<AutomationRuleDetail> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/automations/evaluators/${ruleId}`,
      );
      if (status !== 200) {
        throw new Error(`getAutomationRule: ${ruleId} answered ${status}: ${message}`);
      }
      const rule = json as {
        id?: string;
        name?: string;
        enabled?: boolean;
        sampling_rate?: number;
        trigger_scope?: string;
        type?: string;
        filters?: unknown;
      };
      // Same reasoning as `requireSamplingRate`: defaulting an absent rate or
      // scope would present as the server's default, which is exactly the value
      // these specs are trying to prove was NOT silently applied.
      if (typeof rule.sampling_rate !== 'number' || Number.isNaN(rule.sampling_rate)) {
        throw new Error(`getAutomationRule: ${ruleId} returned no sampling_rate`);
      }
      if (typeof rule.trigger_scope !== 'string') {
        throw new Error(`getAutomationRule: ${ruleId} returned no trigger_scope`);
      }
      if (typeof rule.type !== 'string') {
        throw new Error(`getAutomationRule: ${ruleId} returned no type`);
      }
      return {
        id: String(rule.id ?? ruleId),
        name: String(rule.name ?? ''),
        enabled: rule.enabled ?? true,
        samplingRate: rule.sampling_rate,
        triggerScope: rule.trigger_scope,
        type: rule.type,
        filters: readRuleFilters(ruleId, rule.filters),
      };
    },

    /**
     * A rule's user-facing log stream — the lines `/automation-logs` renders.
     *
     * This is the only place the engine says why it did or did not score a
     * trace: a skipped trace produces a log line and no feedback score, so an
     * absence assertion has nothing else to anchor on.
     *
     * `traceId` narrows the stream to the lines about one trace (opik#9386), the
     * read a Playground metric chip's "logs" link performs. It goes through
     * `rawFetch` because the pinned SDK's `GetEvaluatorLogsByIdRequest` carries
     * `size` and nothing else, so the filter cannot be expressed on it at all —
     * and a parameter the client silently dropped would return the WHOLE stream,
     * which is exactly the regression a scoped read exists to catch.
     */
    async getAutomationRuleLogs(
      ruleId: string,
      opts: { size?: number; traceId?: string } = {},
    ): Promise<AutomationRuleLogRef[]> {
      const size = opts.size ?? 1000;
      if (opts.traceId === undefined) {
        const page = await opik.api.automationRuleEvaluators.getEvaluatorLogsById(ruleId, { size });
        return (page.content ?? []).map((item) =>
          readRuleLogItem(item.level, item.message, item.markers),
        );
      }
      const query = new URLSearchParams({ size: String(size), trace_id: opts.traceId });
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/automations/evaluators/${ruleId}/logs`,
        { query },
      );
      if (status !== 200) {
        throw new Error(
          `getAutomationRuleLogs: expected 200 for rule '${ruleId}' scoped to trace ` +
            `'${opts.traceId}', got ${status}: ${message}`,
        );
      }
      const content = (json as { content?: unknown } | null)?.content;
      if (!Array.isArray(content)) {
        throw new Error(
          `getAutomationRuleLogs: rule '${ruleId}' scoped to trace '${opts.traceId}' ` +
            `answered no 'content' array: ${message}`,
        );
      }
      return content.map((raw) => {
        const item = (raw ?? {}) as Record<string, unknown>;
        return readRuleLogItem(item['level'], item['message'], item['markers']);
      });
    },

    /**
     * Why each rule has not scored one trace —
     * `GET /v1/private/automations/evaluators/traces/{trace_id}/scoring-statuses`
     * (opik#9386), the read behind a Playground metric chip and a test-suite
     * row's assertion cell.
     *
     * `rawFetch` because the pinned SDK has no binding for the endpoint at all.
     *
     * A rule with NO entry is as load-bearing as one with an entry: a rule that
     * stored every score it was due has its status cleared, so the list is only
     * meaningful read by exhaustion against the rules the project holds. The
     * list is also only written for `source=experiment` traces — a production
     * trace answers an empty list however many rules scored it — so an empty
     * answer is never on its own evidence that scoring failed to report.
     */
    async getTraceScoringStatuses(traceId: string): Promise<OnlineScoringStatusRef[]> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/automations/evaluators/traces/${traceId}/scoring-statuses`,
      );
      if (status !== 200) {
        throw new Error(
          `getTraceScoringStatuses: expected 200 for trace '${traceId}', got ${status}: ${message}`,
        );
      }
      const content = (json as { content?: unknown } | null)?.content;
      if (!Array.isArray(content)) {
        throw new Error(
          `getTraceScoringStatuses: trace '${traceId}' answered no 'content' array: ${message}`,
        );
      }
      return content.map((raw, index) => readScoringStatus(raw, traceId, index));
    },

    /**
     * One provider's curated rows from `GET /v1/private/llm/models`.
     *
     * `rawFetch` rather than the typed client: the pinned SDK has no binding
     * for this endpoint at all. Same reason as `getProjectStats`.
     *
     * Throws when the provider is absent instead of answering `[]`. An empty
     * list and "this provider is not in the catalog" are the same value to a
     * caller iterating it, and the second one would make every per-model
     * assertion below it vacuously pass — a spec that asserted nothing while
     * reporting green.
     */
    async getLlmCatalogModels(provider: string): Promise<LlmCatalogModelRef[]> {
      const { status, message, json } = await rawFetch('GET', '/v1/private/llm/models');
      if (status !== 200) {
        throw new Error(`getLlmCatalogModels: expected 200, got ${status}: ${message}`);
      }
      const byProvider = (json ?? {}) as Record<string, unknown>;
      const rows = byProvider[provider];
      if (!Array.isArray(rows)) {
        throw new Error(
          `getLlmCatalogModels: the catalog carries no '${provider}' provider ` +
            `(it has: ${Object.keys(byProvider).join(', ') || 'nothing'})`,
        );
      }
      return rows.map((row) => {
        const model = (row ?? {}) as {
          id?: unknown;
          label?: unknown;
          params?: { effort?: { accepted?: unknown; levels?: unknown; default?: unknown } };
        };
        const effort = model.params?.effort ?? {};
        return {
          id: String(model.id),
          label: typeof model.label === 'string' ? model.label : null,
          effort: {
            accepted: effort.accepted === true,
            levels: Array.isArray(effort.levels) ? effort.levels.map(String) : [],
            default: typeof effort.default === 'string' ? effort.default : null,
          },
        };
      });
    },

    /**
     * One `POST /v1/private/chat/completions`, reported rather than thrown.
     *
     * The status and the message together ARE the contract here: the parameter
     * gate opik#8928 moved onto the catalog refuses a request during mapping,
     * before any provider is called, with a 400 whose text names the model, the
     * effort and — when the row curates any levels — the whole supported list.
     * A helper that threw on non-2xx would discard exactly the half a gate
     * assertion reads.
     *
     * **This endpoint reaches the provider when the gate lets a request
     * through.** A caller probing the gate must therefore send an effort the
     * row cannot accept, which is refused for free; see
     * `probeAnthropicEffortGate` for the sentinel that makes that reliable.
     *
     * `completion` is the decoded body of a request that DID reach a provider —
     * the other half of this endpoint, which a gate assertion never sees. Null
     * whenever the body is not a completion (every refusal, whose text is in
     * `message`), so a caller asserting about an answer has to establish it got
     * one before reading it.
     */
    async postChatCompletion(args: {
      model: string;
      /** Lowercase roles — this endpoint deserializes langchain4j's own enum. */
      messages?: Array<{ role: string; content: string }>;
      customParameters?: Record<string, unknown>;
    }): Promise<RawApiResult & { completion: ChatCompletionRef | null }> {
      const { status, message, location, json } = await rawFetch(
        'POST',
        '/v1/private/chat/completions',
        {
          body: {
            model: args.model,
            messages: args.messages ?? [{ role: 'user', content: 'Reply with the word OK.' }],
            ...(args.customParameters === undefined
              ? {}
              : { custom_parameters: args.customParameters }),
          },
        },
      );
      return { status, message, location, completion: toChatCompletionRef(json) };
    },

    /**
     * The same call with `stream: true` — a genuinely separate code path, and
     * the only one the Playground ever takes (`useCompletionProxyStreaming`).
     *
     * `ChatCompletionService.getMessageHandler` builds the error envelope on
     * this branch independently of the one `create()` throws, so the two can
     * disagree about a provider failure's status; reading the frames is the only
     * way to see what the streaming half reported.
     *
     * Hand-rolled rather than routed through `rawFetch`: that helper calls
     * `res.text()` on a JSON answer and surfaces one `message`, which would
     * flatten the stream into a blob with no frame boundaries and no order.
     *
     * Only for a call that is expected to END — a failing provider, which
     * answers one error frame and `[DONE]`. `signal` is an upper bound, not a
     * wait: a stream that is still producing tokens when it fires aborts, and
     * the resulting error names this helper rather than looking like a timeout
     * in the spec.
     */
    async postChatCompletionStream(args: {
      model: string;
      /** Lowercase roles — this endpoint deserializes langchain4j's own enum. */
      messages?: Array<{ role: string; content: string }>;
      timeoutMs?: number;
    }): Promise<SseCompletionResult> {
      const headers: Record<string, string> = {
        Accept: 'text/event-stream',
        'Content-Type': 'application/json',
        'Comet-Workspace': env.workspace,
      };
      const key = apiKey ?? env.apiKey;
      if (key) headers['Authorization'] = key;

      const res = await fetch(`${env.apiBaseUrl}/v1/private/chat/completions`, {
        method: 'POST',
        headers,
        body: JSON.stringify({
          model: args.model,
          messages: args.messages ?? [{ role: 'user', content: 'Reply with the word OK.' }],
          stream: true,
        }),
        signal: AbortSignal.timeout(args.timeoutMs ?? 60_000),
      });
      const body = await res.text();
      // Events are separated by a blank line and each carries one `data:` field
      // (the resource builds its ChunkedOutput with an explicit "\n\n"
      // separator). Anything that is not a `data:` line — a comment, a trailing
      // newline — is dropped rather than reported as an empty frame, so a frame
      // count is a count of payloads.
      const frames = body
        .split(/\r?\n\r?\n/)
        .flatMap((block) => block.split(/\r?\n/))
        .map((line) => line.trim())
        .filter((line) => line.startsWith('data:'))
        .map((line) => line.slice('data:'.length).trim());
      return { status: res.status, frames };
    },

    async deleteAutomationRule(projectId: string, ruleId: string): Promise<void> {
      try {
        await opik.api.automationRuleEvaluators.deleteAutomationRuleEvaluatorBatch({
          projectId,
          body: { ids: [ruleId] },
        });
      } catch (err) {
        if (isNotFoundError(err)) return;
        throw err;
      }
    },

    /**
     * One page of `GET /v1/private/traces/threads` — the exact read the Threads
     * view issues, including its `filters` and time window.
     *
     * `filters` is passed through verbatim rather than built here: the whole
     * point of the thread-prefilter tests is to drive a *specific* field and
     * operator (an EQUAL on `id` takes a different backend branch than a
     * CONTAINS), so the caller must own that choice.
     *
     * `search` is the free-text term the Threads tab's "Search by anything" box
     * commits as `threads_search`, and it is a THIRD branch again — `ThreadDAO`
     * has its own clause, matching a thread's id and the input/output of the
     * traces it aggregates, which is neither `TraceDAO`'s nor `SpanDAO`'s. It
     * also fronts the week pre-pass opik#8778 put in (`traces_partitioned &&
     * search_text`), reachable on no other parameter combination.
     *
     * `page` so a caller can walk the searched listing: a thread lost at a page
     * boundary is the same silent shortfall the trace-side walk exists to catch.
     *
     * `sorting` is a FOURTH branch again, and the only way to reach one of the
     * two copies of the search clause from outside. `ThreadDAO` resolves a page
     * from a narrow id-only pre-pass whenever every sort and filter is
     * computable from that scan (`isPagePushdownEligible`); a sort on a field
     * outside `PAGE_PUSHDOWN_SORT_FIELDS` — cost, usage, feedback scores — or a
     * filter on `first_message`/`last_message` sends the read down the full-scan
     * copy instead. Both copies carry their own rendering of the search clause,
     * so a spec that only ever read unsorted has exercised one of them.
     *
     * `truncate` is a FIFTH branch, and the one the Threads TABLE actually asks
     * for (`ThreadsTab` passes the workspace's `truncation_on_tables`, default
     * on). It selects a different pair of columns — `truncated_first_message` /
     * `truncated_last_message` plus the `*_length >= *_truncation_threshold`
     * flags — and those flags change the SHAPE of what comes back: a message at
     * or over the threshold is serialised as a JSON *string* holding the capped
     * prefix, while a shorter one comes back as the parsed object. Not defaulted
     * here, so sending nothing stays a distinguishable request from sending
     * `false`.
     */
    async listThreads(
      args: {
        projectId: string;
        filters?: BackendFilter[];
        search?: string;
        sorting?: BackendSort[];
        page?: number;
        size?: number;
        truncate?: boolean;
      } & ReadWindow,
    ): Promise<{ total: number; threads: ThreadRowRef[] }> {
      const page = await opik.api.traces.getTraceThreads({
        projectId: args.projectId,
        size: args.size ?? 100,
        page: args.page ?? 1,
        ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
        ...(args.search === undefined ? {} : { search: args.search }),
        ...(args.sorting?.length ? { sorting: JSON.stringify(args.sorting) } : {}),
        ...(args.truncate === undefined ? {} : { truncate: args.truncate }),
        ...(args.fromTime ? { fromTime: args.fromTime } : {}),
        ...(args.toTime ? { toTime: args.toTime } : {}),
      });
      return {
        total: Number(page.total ?? 0),
        threads: (page.content ?? []).map((t) => ({
          id: String(t.id ?? ''),
          // null and 0 are different answers from this endpoint (an absent
          // aggregate is not a zero one), so they must not be collapsed.
          numberOfMessages: t.numberOfMessages ?? null,
          totalEstimatedCost: t.totalEstimatedCost ?? null,
          usage: t.usage ?? null,
          duration: t.duration ?? null,
          startTime: t.startTime ? new Date(t.startTime).toISOString() : null,
          endTime: t.endTime ? new Date(t.endTime).toISOString() : null,
          status: t.status ? String(t.status) : null,
          firstMessage: t.firstMessage ?? null,
          lastMessage: t.lastMessage ?? null,
        })),
      };
    },

    /**
     * One thread by id — `POST /v1/private/traces/threads/retrieve`.
     *
     * Two things live here that nothing else can reach:
     *
     *  - the feedback scores attached to the THREAD itself. Not derivable from
     *    `listThreads`: the row shape that view renders carries the aggregates,
     *    not the scores. Thread-level metrics (`evaluate_threads`) write here
     *    and nowhere else — a score on a thread is not a score on any of its
     *    traces — so this is the only API read that can confirm one landed.
     *  - the aggregate `find_thread_by_id` computes, which opik#8735 rewrote to
     *    be restricted to the requested `thread_id`. `listThreads` answers the
     *    same numbers from an INDEPENDENTLY written query, which is what makes
     *    comparing the two worth doing rather than circular.
     *
     * `truncate` is the endpoint's own flag and a separate code path in that
     * rewrite, not a display option — a spec about the aggregate has to drive
     * both or it has only covered half of what changed.
     */
    async getThread(args: {
      projectId: string;
      threadId: string;
      truncate?: boolean;
    }): Promise<ThreadDetail> {
      const thread = await opik.api.traces.getTraceThread({
        projectId: args.projectId,
        threadId: args.threadId,
        ...(args.truncate === undefined ? {} : { truncate: args.truncate }),
      });
      return {
        id: String(thread.id ?? ''),
        projectId: String(thread.projectId ?? ''),
        threadModelId: thread.threadModelId ?? null,
        feedbackScores: (thread.feedbackScores ?? []).map((fs) => ({
          name: fs.name,
          value: Number(fs.value),
          reason: fs.reason ?? null,
          source: String(fs.source),
        })),
        numberOfMessages: thread.numberOfMessages ?? null,
        totalEstimatedCost: thread.totalEstimatedCost ?? null,
        usage: thread.usage ?? null,
        duration: thread.duration ?? null,
        startTime: thread.startTime ? new Date(thread.startTime).toISOString() : null,
        endTime: thread.endTime ? new Date(thread.endTime).toISOString() : null,
        firstMessage: thread.firstMessage ?? null,
        lastMessage: thread.lastMessage ?? null,
      };
    },

    /**
     * Close threads through ONE `PUT /v1/private/traces/threads/close`.
     *
     * `threadIds` (plural) deliberately, even for a single id: the endpoint
     * accepts either, but the batch form is a different code path — one close
     * makes the publisher's grouped pass read every thread's persisted sampling
     * decision in a single sweep and fan the sampled ones out to one scoring
     * stream entry EACH (#8162; before it, one entry carried the whole list). A
     * spec that closed n threads in n calls would drive n separate one-thread
     * sweeps and prove nothing about the grouped one.
     *
     * Closing is not incidental for thread-scope online scoring, it is the
     * trigger: an open thread is never scored.
     */
    async closeThreads(args: { projectName: string; threadIds: string[] }): Promise<void> {
      await opik.api.traces.closeTraceThread({
        projectName: args.projectName,
        threadIds: args.threadIds,
      });
    },

    /**
     * `GET /v1/private/traces/threads/stats` under the same filters — the
     * numbers the Threads view's count card shows, flattened to name -> value.
     *
     * Not every stat is scalar: the endpoint's items are a tagged union, and a
     * `PERCENTAGE` one (today, `duration`) carries a `{p50, p90, p99}` object
     * rather than a number. The value type says so, so a caller reading
     * `duration` as a number has to narrow first instead of silently computing
     * on an object. `numericStat()` below is the narrowing helper.
     *
     * `Partial` because the endpoint returns only the stats it has: a plain
     * `Record` would claim every key is present and let a caller read a missing
     * aggregate as though the endpoint had answered. Callers that require a stat
     * must assert it is present rather than testing it into an `if`.
     */
    async getThreadsStats(
      args: {
        projectId: string;
        filters?: BackendFilter[];
        /**
         * The same free-text term `listThreads` takes. The count card above the
         * Threads table comes from here while the rows come from there, so a
         * spec that only read one of the two could not catch the pair
         * disagreeing — which is how a user sees "3 threads" above a table
         * holding one.
         */
        search?: string;
      } & ReadWindow,
    ): Promise<Partial<Record<string, ThreadStatValue>>> {
      const stats = await opik.api.traces.getTraceThreadStats({
        projectId: args.projectId,
        ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
        ...(args.search === undefined ? {} : { search: args.search }),
        ...(args.fromTime ? { fromTime: args.fromTime } : {}),
        ...(args.toTime ? { toTime: args.toTime } : {}),
      });
      return Object.fromEntries(
        (stats.stats ?? []).map((s) => {
          const value = (s as { value?: ThreadStatValue }).value;
          return [String(s.name ?? ''), value ?? null];
        }),
      );
    },

    /**
     * One page of `GET /v1/private/traces` under `filters`, as the envelope's
     * `total` plus the row ids — the full answer, not just the rows.
     *
     * The counterpart to `listTraceIds`, which drops `total` on the floor. A
     * filter can fail in two ways that look alike from the ids alone: it can
     * return the wrong rows, and it can return the right rows beside a `total`
     * that counted more of them (the listing and the count are separate
     * queries over the same clause). A spec asserting a filter is EXACT wants
     * both pinned, so this returns both and the caller compares each.
     *
     * `total` is asserted to be a number rather than defaulted: an envelope
     * that stopped carrying it would otherwise compare as 0 against a seed that
     * expected 0, which is the one case where the bug and the expectation agree.
     */
    async listTracePage(
      args: { projectId: string; filters?: BackendFilter[]; size?: number } & ReadWindow,
    ): Promise<{ total: number; ids: string[] }> {
      const page = await withRateLimitRetry(() =>
        opik.api.traces.getTracesByProject({
          projectId: args.projectId,
          size: args.size ?? 200,
          page: 1,
          truncate: true,
          ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
          ...(args.fromTime ? { fromTime: args.fromTime } : {}),
          ...(args.toTime ? { toTime: args.toTime } : {}),
        }),
      );
      if (typeof page.total !== 'number') {
        throw new Error(
          'listTracePage: the traces listing carried no numeric `total` — that field is ' +
            'half of what an exactness assertion compares, so it cannot be assumed.',
        );
      }
      return { total: page.total, ids: (page.content ?? []).map((t) => String(t.id)) };
    },

    /**
     * Trace ids visible for a project under `filters` and an optional window —
     * `GET /v1/private/traces`. Returned as ids only: these tests assert *which*
     * traces a scoped view is entitled to, never their content.
     *
     * Use `listTracePage` above when the envelope's `total` is part of the
     * question — a filter can return the right rows beside a wrong count.
     */
    async listTraceIds(
      args: { projectId: string; filters?: BackendFilter[]; size?: number } & ReadWindow,
    ): Promise<string[]> {
      // The traces listing is limited per workspace like the spans one.
      const page = await withRateLimitRetry(() =>
        opik.api.traces.getTracesByProject({
          projectId: args.projectId,
          size: args.size ?? 200,
          page: 1,
          truncate: true,
          ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
          ...(args.fromTime ? { fromTime: args.fromTime } : {}),
          ...(args.toTime ? { toTime: args.toTime } : {}),
        }),
      );
      return (page.content ?? []).map((t) => String(t.id));
    },

    /**
     * One thread's traces, in start-time order, carrying the `metadata` the
     * row was written with — `GET /v1/private/traces` filtered on `thread_id`,
     * which is the exact read the thread Messages panel (`useTracesList`)
     * issues to build its turns.
     *
     * Separate from `listTraceIds` for two reasons, both load-bearing for a
     * spec about what the panel renders:
     *
     *  - ids alone cannot say whether a per-trace flag survived the LIST read.
     *    `getTracePayload` reads `GET /traces/{id}`, a different query: a list
     *    endpoint that dropped `metadata` would leave that by-id read green
     *    while the panel, which never makes it, saw no flag at all.
     *  - `truncate: false`, where `listTraceIds` sends `true`. Truncation is
     *    what the table wants and the opposite of what this wants — the whole
     *    point is to compare the metadata byte-for-byte with what was seeded.
     *
     * `metadata` is `unknown`: the caller asserts the shape it seeded rather
     * than being handed a pre-digested boolean, so a flag that came back under
     * the wrong key, or as the string `"true"`, fails instead of narrowing to
     * the same answer as the real thing.
     */
    async listThreadTraces(args: {
      projectId: string;
      threadId: string;
      size?: number;
    }): Promise<Array<{ id: string; name: string; metadata: unknown }>> {
      const page = await opik.api.traces.getTracesByProject({
        projectId: args.projectId,
        size: args.size ?? 200,
        page: 1,
        truncate: false,
        filters: JSON.stringify([
          { field: 'thread_id', operator: '=', value: args.threadId, type: 'string' },
        ] satisfies BackendFilter[]),
      });
      // The endpoint answers newest-first; the panel renders oldest-first, and
      // every caller here asserts on chronological order, so reverse once here
      // rather than in each spec.
      return (page.content ?? [])
        .map((t) => ({
          id: String(t.id ?? ''),
          name: t.name ?? '',
          metadata: t.metadata ?? null,
        }))
        .reverse();
    },

    /**
     * Span ids visible for a project under `filters` — `GET /v1/private/spans`,
     * the read behind the Spans table.
     *
     * The counterpart to `listTraceIds`, and separate from `listSpanRefs`
     * because that one takes no filters at all. A spec that drives a quick
     * filter in the UI needs to know what the SAME filter returns server-side,
     * or "the table narrowed to one row" says nothing about whether it narrowed
     * to the right one.
     *
     * `withRateLimitRetry` for the reason `listTraceIds` and `listTracePage`
     * take it: the spans listing is limited per WORKSPACE (`getSpans:{workspaceId}`),
     * so the budget is shared with every other worker and with the browser's
     * own reads of the same endpoint — a caller's own call rate says nothing
     * about whether it will be shed. Added for 2.4.5: this was the one listing
     * reader of the three without it, and a raw 429 surfaced here as
     * `otel-dotted-metadata-key-filter` failing on a staging run under two
     * workers while passing alone.
     */
    async listSpanIds(
      args: { projectId: string; filters?: BackendFilter[]; size?: number } & ReadWindow,
    ): Promise<string[]> {
      const page = await withRateLimitRetry(() =>
        opik.api.spans.getSpansByProject({
          projectId: args.projectId,
          size: args.size ?? 200,
          page: 1,
          truncate: true,
          ...(args.filters?.length ? { filters: JSON.stringify(args.filters) } : {}),
          ...(args.fromTime ? { fromTime: args.fromTime } : {}),
          ...(args.toTime ? { toTime: args.toTime } : {}),
        }),
      );
      return (page.content ?? []).map((s) => String(s.id));
    },

    /**
     * `POST /v1/private/otel/v1/traces` — the OTLP ingestion endpoint, as an
     * OTLP/JSON export.
     *
     * The estate reaches this endpoint nowhere else. Every other span seed
     * writes `POST /v1/private/spans` with `provider` as a literal field, which
     * bypasses `ProviderResolvers` entirely — so the whole OTel attribute
     * mapping (provider aliasing, `gen_ai.usage.*` key translation, model
     * resolution) has never run in e2e. It is the class of gap that reads as
     * coverage forever, because the failure is a $0.00 cost rather than an error.
     *
     * Three protocol details the caller must not have to know:
     *
     *  - **`traceId`/`spanId` are protobuf `bytes`, so they go on the wire as
     *    BASE64, not hex.** OTLP/JSON's own spec says hex, but the endpoint
     *    parses with `JsonFormat.parser()` (see `OtelJsonMessageBodyReader`),
     *    which implements plain proto3 JSON — and proto3 JSON encodes `bytes`
     *    as base64. A hex id is accepted as a *different*, wrong id or rejected
     *    outright, so this converts.
     *  - **The project comes from the `projectName` header** (`RequestContext.
     *    PROJECT_NAME`), not from the body, and defaults to the workspace's
     *    default project when absent — which would scatter a seed outside the
     *    run prefix. Always sent.
     *  - **`opik.trace_id` attaches the spans to a trace that already exists**
     *    rather than letting the service mint one from the OTLP trace id
     *    (`OpenTelemetryMapper.extractOpikTraceId`). That is what lets a caller
     *    read its spans back with `listSpanCosts({ traceId })` and open them in
     *    the panel by id, exactly as an SDK-seeded trace's spans are read —
     *    without having to re-derive the UUID the service would have minted.
     *
     * The endpoint answers 200 with an empty body, not 201: it is an OTLP
     * collector endpoint, and `ExportTraceServiceResponse` is the shape a real
     * exporter expects. Thrown on by default, because an export the backend
     * refused stores nothing and would otherwise surface as an empty read
     * further down the fixture — unless the caller asks for the answer with
     * `tolerateRefusal`, for which see below.
     *
     * The answer is also RETURNED, so a caller that set `tolerateRefusal` can
     * assert the acceptance itself. Callers that did not can ignore it.
     */
    async postOtelSpans(args: {
      projectName: string;
      /**
       * The Opik trace these spans attach to, sent as `opik.trace_id` on each.
       * Must be a UUIDv7 — `extractOpikTraceId` runs it through `parseUUIDv7`
       * and silently ignores anything else, which would put the spans on a
       * freshly minted trace instead and leave every read below looking at an
       * empty one.
       */
      opikTraceId: string;
      spans: OtelSpanSeed[];
      /**
       * The instrumentation scope name. Left unset by default: the service maps
       * it to `metadata.integration` only for names it recognises, and a seed
       * claiming an integration it is not changes which attribute rules apply.
       */
      scopeName?: string;
      /**
       * Return a non-200 instead of throwing on it, so the ACCEPTANCE of the
       * export is a thing the spec asserts rather than a precondition the seed
       * enforces on its behalf.
       *
       * Set by a seed whose export is under test for being accepted at all —
       * `otel-reported-cost-spans` carries string-valued
       * `gen_ai.usage.cost.currency`/`.source`, which before opik#9499 reached
       * the `gen_ai.usage.` prefix rule and had the WHOLE export rejected. A
       * throwing seed would surface that regression as a fixture error, which
       * reads like broken test plumbing rather than the product refusing a
       * valid export; and an `expect(200).toBe(200)` written after a helper
       * that already threw on anything else is a tautology. Returning the
       * answer is what makes the assertion real.
       *
       * Off by default: for every other caller an export that did not land is
       * a seeding failure, and failing at the seed is where it is cheapest to
       * read.
       */
      tolerateRefusal?: boolean;
    }): Promise<{ status: number; message: string }> {
      if (args.spans.length === 0) {
        throw new Error('postOtelSpans: an export with no spans is a no-op the backend answers 200 for');
      }
      // A key in both maps would go on the wire twice, and the mapper would
      // resolve it to whichever copy it read last — so an assertion about the
      // structured encoding could silently be reading the scalar one. Refused
      // here, where the seed is still legible, rather than at the assertion.
      for (const span of args.spans) {
        const collisions = Object.keys(span.anyValueAttributes ?? {}).filter(
          (key) => key in span.attributes,
        );
        if (collisions.length > 0) {
          throw new Error(
            `postOtelSpans: span '${span.name}' states ${collisions.join(', ')} in both ` +
              '`attributes` and `anyValueAttributes`; one attribute key must have one value',
          );
        }
      }
      // One OTLP trace id for the batch and one span id each. These are the
      // ids the PROTOCOL needs; what the spans are actually stored under is
      // decided by `opik.trace_id` above and by `convertOtelIdToUUIDv7`.
      const otelTraceId = randomOtelId(16);
      const startNanos = BigInt(Date.now()) * 1_000_000n;

      const toAnyValue = toOtelAnyValue;

      const { status, message } = await rawFetchWithHeaders(
        'POST',
        '/v1/private/otel/v1/traces',
        { projectName: args.projectName },
        {
          resourceSpans: [
            {
              scopeSpans: [
                {
                  ...(args.scopeName === undefined
                    ? {}
                    : { scope: { name: args.scopeName } }),
                  spans: args.spans.map((span, index) => ({
                    traceId: hexToBase64(otelTraceId),
                    spanId: hexToBase64(randomOtelId(8)),
                    name: span.name,
                    // SPAN_KIND_CLIENT — what an instrumented LLM call is.
                    kind: 3,
                    startTimeUnixNano: String(startNanos + BigInt(index)),
                    endTimeUnixNano: String(startNanos + BigInt(index) + 1_000_000n),
                    attributes: [
                      {
                        key: 'opik.trace_id',
                        value: { stringValue: args.opikTraceId },
                      },
                      ...Object.entries(span.attributes).map(([key, value]) => ({
                        key,
                        value: toAnyValue(value),
                      })),
                      // Stated `AnyValue`s, passed through untouched — the
                      // whole point of the second map. Collision-checked above.
                      ...Object.entries(span.anyValueAttributes ?? {}).map(
                        ([key, value]) => ({ key, value }),
                      ),
                    ],
                  })),
                },
              ],
            },
          ],
        },
      );
      if (status !== 200 && args.tolerateRefusal !== true) {
        throw new Error(
          `postOtelSpans: expected 200 for ${args.spans.length} span(s) into ` +
            `'${args.projectName}', got ${status}: ${message}`,
        );
      }
      return { status, message };
    },

    /**
     * `POST /v1/private/otel/v1/traces` for an export that ROUTES ITSELF —
     * resource attributes, per-span attributes, and per-span OTLP trace ids,
     * with no `opik.trace_id` anywhere.
     *
     * The sibling of `postOtelSpans`, which cannot express this and should not
     * be made to: it attaches spans to a caller-minted trace, which is the one
     * thing an assertion about `opik.project_name` routing must not do (see
     * `OtelExportSpanSeed`). Here the service mints the trace itself, from the
     * OTLP trace id, in whichever project the attribute resolves to — so the
     * caller learns which project won by reading the projects back, which is
     * exactly the user-visible question opik#9036 is about.
     *
     * Three things this deliberately does differently:
     *
     *  - **The status is RETURNED, not thrown on.** The export's own answer is
     *    part of what a routing spec asserts: a multi-project export that
     *    answers `409` stores only some of its spans, and a helper that threw
     *    would turn that into an error with no way to say "the export was
     *    refused" apart from "the spans never landed".
     *  - **`resourceAttributes` go on `resource.attributes`**, the level a real
     *    Collector sets a service-wide project name at, and a different branch
     *    of `OpenTelemetryMapper` from the span-level one — so the two can
     *    regress apart and a spec wants to drive each.
     *  - **No `opik.trace_id` is ever added.** Not even optionally: a caller
     *    who wants one wants `postOtelSpans`.
     *
     * `projectNameHeader` is still always sent, for the reason `postOtelSpans`
     * gives — absent, the endpoint falls back to the workspace's DEFAULT
     * project, scattering spans outside the run prefix where no teardown will
     * find them. It is also the fallback under test: every span whose attribute
     * is missing or refused must land there.
     */
    async postOtelExport(args: {
      /** The `projectName` header — the fallback every unrouted span must follow. */
      projectNameHeader: string;
      /** Export-wide attributes, on `resource.attributes`. */
      resourceAttributes?: Record<string, OtelAttributeValue>;
      spans: OtelExportSpanSeed[];
      /**
       * The millisecond every span of this export starts at. Absent means
       * `Date.now()`, which is what a real exporter sends.
       *
       * Stated only when the Opik trace id this export derives has to collide
       * with ANOTHER export's. `OpenTelemetryService` maps an OTLP trace id to
       * an Opik one through Redis under a key that includes the PROJECT
       * (`otelTraceId:<workspace>:<project>:<id>`), so a second export into the
       * same project reuses the mapping whatever its timestamps are — but a
       * second export into a DIFFERENT project finds no mapping and derives the
       * id afresh, from `convertOtelIdToUUIDv7(otelTraceId, minStartMs)`. The
       * derived UUID therefore collides only when the two exports agree on the
       * millisecond as well as on the OTLP id, which is the precondition for
       * the cross-project refusal being a shape rather than a coin toss. See
       * `otel-batch-onto-existing-trace.spec.ts`.
       *
       * Spans are still staggered by one nanosecond each, as below, so this
       * pins the derived millisecond without making every span identical.
       */
      startTimeMs?: number;
    }): Promise<{ status: number; message: string }> {
      if (args.spans.length === 0) {
        throw new Error(
          'postOtelExport: an export with no spans is a no-op the backend answers 200 for',
        );
      }
      // The export's shared id, used by every span that did not state its own.
      const sharedOtelTraceId = randomOtelId(16);
      const startNanos = BigInt(args.startTimeMs ?? Date.now()) * 1_000_000n;

      return rawFetchWithHeaders(
        'POST',
        '/v1/private/otel/v1/traces',
        { projectName: args.projectNameHeader },
        {
          resourceSpans: [
            {
              ...(args.resourceAttributes === undefined
                ? {}
                : {
                    resource: {
                      attributes: Object.entries(args.resourceAttributes).map(
                        ([key, value]) => ({ key, value: toOtelAnyValue(value) }),
                      ),
                    },
                  }),
              scopeSpans: [
                {
                  spans: args.spans.map((span, index) => ({
                    traceId: hexToBase64(span.otelTraceIdHex ?? sharedOtelTraceId),
                    spanId: hexToBase64(randomOtelId(8)),
                    name: span.name,
                    // SPAN_KIND_CLIENT — what an instrumented call is.
                    kind: 3,
                    startTimeUnixNano: String(startNanos + BigInt(index)),
                    endTimeUnixNano: String(startNanos + BigInt(index) + 1_000_000n),
                    attributes: Object.entries(span.attributes ?? {}).map(
                      ([key, value]) => ({ key, value: toOtelAnyValue(value) }),
                    ),
                  })),
                },
              ],
            },
          ],
        },
      );
    },

    /**
     * `POST /v1/private/otel/v1/traces` for an export whose RESOURCE and
     * INSTRUMENTATION SCOPE levels are the subject — opik#9949, which copies
     * both onto the spans beneath them as metadata.
     *
     * The third of the three exporters here, and the only one that can express
     * the envelope whole: a list of `resourceSpans`, each with its own resource
     * attributes and its own list of named, versioned `scopeSpans`, and spans
     * that can name a parent. See `OtelResourceSpanSeed` for why neither
     * sibling could be widened into this instead.
     *
     * Four things it does deliberately:
     *
     *  - **One OTLP trace id for the whole export**, as a Collector batch has.
     *    Not per span, and not optional: every seed here is about one trace's
     *    worth of spans under one or more scopes, and the per-span id
     *    `postOtelExport` offers exists only to fan an export across PROJECTS,
     *    which is a different question (`traces.otel-project-routing`).
     *  - **No `opik.trace_id` anywhere.** The service mints the trace from the
     *    root span, which is the whole point: the trace's metadata is the root
     *    span's metadata, so a caller-attached trace would bypass the copy
     *    under test. The caller learns the trace id by reading its spans back.
     *  - **`parentName` is resolved against the export's own spans**, and an
     *    unknown one throws. A typo'd parent would otherwise silently leave the
     *    span parentless, which makes it a second root and a candidate for
     *    being the span the trace copies its metadata from — turning a
     *    deterministic seed into a race the assertion would lose at random.
     *  - **The status is RETURNED, not thrown on**, like `postOtelExport`: the
     *    export's own answer is part of what a seed asserts, and a byte-capped
     *    or partially-refused export answers 200 while storing less than it was
     *    sent.
     *
     * `projectNameHeader` is always sent, for the reason both siblings give: a
     * request without one falls back to the workspace's DEFAULT project, which
     * scatters spans outside the run prefix where no teardown will find them.
     */
    async postOtelResourceExport(args: {
      /** The `projectName` header — where every span lands absent an `opik.project_name`. */
      projectNameHeader: string;
      resources: OtelResourceSeed[];
    }): Promise<{ status: number; message: string }> {
      const allSpans = args.resources.flatMap((resource) =>
        resource.scopes.flatMap((scope) => scope.spans),
      );
      if (allSpans.length === 0) {
        throw new Error(
          'postOtelResourceExport: an export with no spans is a no-op the backend answers 200 for',
        );
      }
      // One id per span name, minted up front so a `parentName` can be resolved
      // to the id its parent will be sent under. Names must therefore be unique
      // across the whole export — refused here rather than letting the LAST
      // span of a duplicated name silently become every child's parent.
      const spanIdByName = new Map<string, string>();
      for (const span of allSpans) {
        if (spanIdByName.has(span.name)) {
          throw new Error(
            `postOtelResourceExport: two spans are named '${span.name}'; a parentName could ` +
              'not say which one it means',
          );
        }
        spanIdByName.set(span.name, randomOtelId(8));
      }
      for (const span of allSpans) {
        if (span.parentName !== undefined && !spanIdByName.has(span.parentName)) {
          throw new Error(
            `postOtelResourceExport: span '${span.name}' names parent '${span.parentName}', ` +
              'which this export does not send',
          );
        }
      }

      const otelTraceId = randomOtelId(16);
      const startNanos = BigInt(Date.now()) * 1_000_000n;
      // A monotonic offset per span across the whole export, so two spans never
      // share a start time. The panel's span tree orders siblings by start
      // time, so equal stamps would make the rendered order arbitrary.
      let index = 0;

      return rawFetchWithHeaders(
        'POST',
        '/v1/private/otel/v1/traces',
        { projectName: args.projectNameHeader },
        {
          resourceSpans: args.resources.map((resource) => ({
            ...(resource.attributes === undefined
              ? {}
              : {
                  resource: {
                    attributes: Object.entries(resource.attributes).map(([key, value]) => ({
                      key,
                      value: toOtelAnyValue(value),
                    })),
                  },
                }),
            scopeSpans: resource.scopes.map((scope) => ({
              // Omitted entirely when neither field is set: an empty `scope`
              // object and an absent one reach the same `getScope()` default,
              // and sending one would claim the seed cares.
              ...(scope.name === undefined && scope.version === undefined
                ? {}
                : {
                    scope: {
                      ...(scope.name === undefined ? {} : { name: scope.name }),
                      ...(scope.version === undefined ? {} : { version: scope.version }),
                    },
                  }),
              spans: scope.spans.map((span) => {
                const startOffset = BigInt(index++);
                return {
                  traceId: hexToBase64(otelTraceId),
                  spanId: hexToBase64(spanIdByName.get(span.name)!),
                  ...(span.parentName === undefined
                    ? {}
                    : { parentSpanId: hexToBase64(spanIdByName.get(span.parentName)!) }),
                  name: span.name,
                  // SPAN_KIND_CLIENT — what an instrumented call is.
                  kind: 3,
                  startTimeUnixNano: String(startNanos + startOffset),
                  endTimeUnixNano: String(startNanos + startOffset + 1_000_000n),
                  attributes: Object.entries(span.attributes ?? {}).map(([key, value]) => ({
                    key,
                    value: toOtelAnyValue(value),
                  })),
                };
              }),
            })),
          })),
        },
      );
    },

    /**
     * Every span a PROJECT holds — `GET /v1/private/spans` with a project and no
     * trace id — as `{ total, spans }`.
     *
     * `listSpansPage` cannot answer this: it requires a `traceId`, and a span
     * routed by `opik.project_name` is stored under a trace the SERVICE minted,
     * whose id the caller does not know and must not have to re-derive. "Which
     * project holds this span" is the whole claim here, so the project is the
     * only key the read is allowed to need.
     *
     * `total` comes from the envelope rather than from `spans.length`, and both
     * are returned: a caller asserting a project holds exactly its own span
     * needs the population as well as the rows, or an export that also leaked a
     * span into the project would still satisfy a lookup for the expected one.
     */
    async listProjectSpans(args: {
      projectId: string;
      size?: number;
    }): Promise<{ total: number; spans: ProjectSpanRef[] }> {
      const answer = await withRateLimitRetry(() =>
        withReadRetry(() =>
          opik.api.spans.getSpansByProject({
            projectId: args.projectId,
            page: 1,
            size: args.size ?? 100,
            truncate: true,
          }),
        ),
      );
      if (typeof answer.total !== 'number') {
        throw new Error(
          `listProjectSpans(project ${args.projectId}): the 200 response carried no numeric ` +
            "'total' — the envelope is what a dropped span shows up in, so it cannot be assumed.",
        );
      }
      return {
        total: answer.total,
        spans: (answer.content ?? []).map((s) => ({
          id: String(s.id ?? ''),
          name: String(s.name ?? ''),
          traceId: String(s.traceId ?? ''),
        })),
      };
    },

    /**
     * `PUT /v1/private/experiments/cancel` — the stop a Playground or
     * test-suite run takes, reporting the status rather than throwing on it.
     *
     * The status is deliberately returned: a `204` here does NOT mean anything
     * was stopped. `ExperimentExecutionService.stillRunning` filters the ids
     * down to the ones `itemPublisher.isTracked` still holds AND whose status
     * is non-terminal, and answers an empty `Mono` — i.e. the same 204 — when
     * that set is empty. So a caller that reads the status as confirmation is
     * asserting nothing; the claim has to be made against the experiment's own
     * status afterwards, which is what `getExperimentLifecycle` below is for.
     */
    async cancelExperiments(ids: string[]): Promise<RawApiResult> {
      const { status, message, location } = await rawFetch(
        'PUT',
        '/v1/private/experiments/cancel',
        { body: { ids } },
      );
      return { status, message, location };
    },

    /**
     * An experiment's lifecycle as the wire carries it: `status`, `finished_at`
     * and the two item counts a stopped run is read against.
     *
     * Raw rather than through the pinned SDK, which predates both fields —
     * `opik@2.2.74` has no `status` and no `finished_at` on `Experiment`, so
     * going through `opik.api.experiments.getExperimentById` would silently
     * drop exactly what a caller asks this for and leave a lifecycle assertion
     * comparing `undefined` with `undefined`.
     *
     * Every field is read as "absent" rather than defaulted. `status: null` and
     * `finishedAt: null` are facts a caller must assert away before comparing —
     * a `?? 'completed'` here would reproduce the backend's own
     * `ExperimentStatus.fromString` fallback inside the test and make a dropped
     * status read as a healthy one.
     */
    async getExperimentLifecycle(id: string): Promise<ExperimentLifecycle> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/experiments/${id}`,
      );
      if (status !== 200) {
        throw new Error(`GET /v1/private/experiments/${id} -> ${status}: ${message}`);
      }
      const body = (json ?? {}) as {
        status?: unknown;
        finished_at?: unknown;
        created_at?: unknown;
        dataset_item_count?: unknown;
        trace_count?: unknown;
      };
      return {
        status: typeof body.status === 'string' ? body.status : null,
        finishedAt: typeof body.finished_at === 'string' ? body.finished_at : null,
        createdAt: typeof body.created_at === 'string' ? body.created_at : null,
        datasetItemCount:
          typeof body.dataset_item_count === 'number' ? body.dataset_item_count : null,
        traceCount: typeof body.trace_count === 'number' ? body.trace_count : null,
      };
    },

    /**
     * `POST /v1/private/experiments/delete` for SEVERAL ids at once, reporting
     * the status instead of throwing on it.
     *
     * `deleteExperiment` above takes one id and swallows a 404, which is what a
     * teardown wants. This is the caller's-contract version: the batch delete's
     * own answer (204) is part of what opik#8607 is about — the event listener
     * threw AFTER the delete had committed, so "the delete reported success"
     * and "the bookkeeping is right" are two separate claims and a spec has to
     * be able to make them separately.
     */
    async deleteExperimentsBatch(ids: string[]): Promise<RawApiResult> {
      const { status, message, location } = await rawFetch(
        'POST',
        '/v1/private/experiments/delete',
        { body: { ids } },
      );
      return { status, message, location };
    },

    /**
     * Create a trace with an explicit id and `source`. The SDK bridge always
     * emits `source=sdk`; the optimization-trial overlay filters on
     * `source=optimization`, so a trial-log fixture cannot be built through the
     * bridge and has to go through the REST write directly.
     *
     * The id is caller-supplied because `createTrace` returns 204 with no body,
     * and these tests assert on exact trace ids.
     *
     * `source: null` means "write no `source` key at all" — the shape every
     * pre-source-tracking row has, and the one `TraceDAO` now binds as
     * `'unknown'` rather than a typed NULL (opik#8514). Spelled as an explicit
     * `null` rather than an omitted argument so a caller has to state that the
     * absence is the point; a defaulted `'sdk'` would quietly turn the legacy
     * case into the ordinary one.
     *
     * The union is every value `api.Source` admits on ingest, `evaluator`
     * included — the whole enum, deliberately, because a spec whose subject is
     * an `= sdk` filter has to be able to seed EVERY value that filter is
     * supposed to exclude. A union missing one leaves that value untested and
     * reads as though the enum were shorter than it is. `unknown` is absent
     * here for the same reason it is absent from the enum: the endpoint refuses
     * it on ingest, and `source: null` is how a caller writes that row.
     *
     * Written through `rawFetch` rather than the pinned SDK because the SDK
     * validates the request body against `JsonListStringWrite`, which admits an
     * object, an array OF OBJECTS, or a string — while the endpoint itself
     * stores a bare `JsonNode` and happily accepts a number or an array of
     * scalars. Those are exactly the shapes
     * `online-evaluation-non-object-sections.spec.ts` exists to seed, and the
     * SDK rejects them client-side before the request is made.
     */
    async createTraceWithSource(args: {
      id: string;
      projectName: string;
      name: string;
      source: 'sdk' | 'experiment' | 'playground' | 'optimization' | 'evaluator' | null;
      input?: TraceJsonSection;
      output?: TraceJsonSection;
      metadata?: Record<string, unknown>;
      /**
       * Groups this trace into a conversation. Threads are not created directly:
       * the backend materialises a thread model from the traces that share a
       * `thread_id`, which is also when it decides which thread-scope rules
       * sample it — so a rule has to exist before the first trace is written.
       */
      threadId?: string;
      startTime?: Date;
      /**
       * Set this to make the trace eligible for online scoring.
       * `OnlineScoringSampler.onTracesCreated` drops every trace with a null
       * `end_time` as a partial write, so a trace seeded without one is never
       * scored — and a scoring spec built on it would assert nothing.
       */
      endTime?: Date;
      /**
       * Set to make the trace count toward the project's error statistics. The
       * SDK bridge can seed this too, but only for a trace whose id it mints
       * itself — and a trace placed inside or outside a window by its id has to
       * supply its own.
       */
      errorInfo?: { exceptionType: string; message: string; traceback: string };
      /**
       * The trace's `environment` tag — the column the Logs tabs' environment
       * filter matches on (opik#9177), and the name the backend registers in
       * the workspace's environment list when it first sees it.
       *
       * Deliberately not defaulted: a trace written with no `environment` is
       * the "Untagged" case the filter has its own branch for, so "absent" and
       * "some string" are different seeds and the caller has to say which.
       */
      environment?: string;
    }): Promise<string> {
      await postSeedWrite('/v1/private/traces', `createTraceWithSource '${args.name}'`, {
        id: args.id,
        project_name: args.projectName,
        name: args.name,
        ...(args.source === null ? {} : { source: args.source }),
        ...(args.threadId ? { thread_id: args.threadId } : {}),
        ...(args.environment === undefined ? {} : { environment: args.environment }),
        start_time: (args.startTime ?? new Date()).toISOString(),
        ...(args.endTime ? { end_time: args.endTime.toISOString() } : {}),
        ...(args.errorInfo
          ? {
              error_info: {
                exception_type: args.errorInfo.exceptionType,
                message: args.errorInfo.message,
                traceback: args.errorInfo.traceback,
              },
            }
          : {}),
        ...(args.input === undefined ? {} : { input: args.input }),
        ...(args.output === undefined ? {} : { output: args.output }),
        ...(args.metadata ? { metadata: args.metadata } : {}),
      });
      return args.id;
    },

    /**
     * `POST /v1/private/traces/batch` — many traces in one request.
     *
     * The trace equivalent of `createSpansBatch`, and for the same reason: a
     * comparison wide enough to be worth exporting is hundreds of traces, and
     * writing them one at a time through `createTraceWithSource` is both slow
     * and the quickest route to the workspace ingestion rate limit — which
     * surfaces as a seed that half landed, the worst possible input to a spec
     * whose subject is "the export covers the whole result set".
     *
     * `source` is fixed at `sdk`: these are experiment evaluation traces, which
     * is what the SDK's own `evaluate()` writes, and the compare grid reads
     * them through the experiment item rather than through a source filter.
     */
    async createTracesBatch(args: {
      projectName: string;
      traces: TraceBatchSeed[];
    }): Promise<void> {
      // The endpoint's own cap. Chunking here would hide from the caller that
      // the seed is no longer one atomic write.
      if (args.traces.length < 1 || args.traces.length > 1000) {
        throw new Error(
          `createTracesBatch: the endpoint accepts 1..1000 traces, got ${args.traces.length}`,
        );
      }
      const now = new Date();
      await postSeedWrite(
        '/v1/private/traces/batch',
        `createTracesBatch of ${args.traces.length} into '${args.projectName}'`,
        {
          traces: args.traces.map((trace) => ({
            id: trace.id,
            project_name: args.projectName,
            name: trace.name,
            start_time: (trace.startTime ?? now).toISOString(),
            end_time: (trace.endTime ?? now).toISOString(),
            source: 'sdk' as const,
            ...(trace.threadId ? { thread_id: trace.threadId } : {}),
            ...(trace.environment === undefined ? {} : { environment: trace.environment }),
            ...(trace.tags === undefined ? {} : { tags: trace.tags }),
            ...(trace.input === undefined ? {} : { input: trace.input }),
            ...(trace.output === undefined ? {} : { output: trace.output }),
            ...(trace.metadata === undefined ? {} : { metadata: trace.metadata }),
            ...(trace.tags === undefined ? {} : { tags: trace.tags }),
          })),
        },
        204,
      );
    },

    /**
     * `POST /v1/private/guardrails` — guardrail validations against a trace.
     *
     * The only writer for the one join on the trace read that nothing in this
     * estate had ever produced. `GET /v1/private/traces/{id}` carries
     * `guardrails_validations`, opik#9643 re-keyed its subquery on
     * `(id, project_id)` and added `project_id` to its `LIMIT 1 BY` dedup, and
     * no fixture, client method or spec could put a row there to notice.
     *
     * Scoped by `project_name` rather than by the entity: `Guardrail` carries
     * its own project, and a row written without one lands in the workspace's
     * Default Project — outside the run prefix the teardown sweeps, and
     * attributed to a project no assertion here is about.
     *
     * NOT deletable. The resource exposes a batch create and a validation
     * endpoint and no delete at all, so these rows outlive the test; they are
     * keyed to a project and a trace that teardown removes, which is what makes
     * that acceptable rather than a leak worth working around.
     */
    async createGuardrailsBatch(args: {
      projectName: string;
      guardrails: GuardrailSeed[];
    }): Promise<void> {
      await postSeedWrite(
        '/v1/private/guardrails',
        `createGuardrailsBatch of ${args.guardrails.length} into '${args.projectName}'`,
        {
          guardrails: args.guardrails.map((guardrail) => ({
            entity_id: guardrail.entityId,
            secondary_id: guardrail.secondaryId,
            project_name: args.projectName,
            name: guardrail.name,
            result: guardrail.result,
            config: guardrail.config,
            details: guardrail.details,
          })),
        },
        204,
      );
    },

    /**
     * Create one span under an existing trace, with an explicit id and `source`.
     *
     * There is no span equivalent of the `trace` fixture because the estate's
     * only span seeder is `sdkClient.python.createNestedTrace`, which writes a
     * whole trace and its spans in one call. A spec whose subject is the ORDER
     * in which spans reach the online-scoring stream needs them written one at a
     * time, each with its own confirmed 201.
     *
     * `source: 'sdk'` is mandatory for online scoring: `OnlineScoringSpanSampler`
     * keeps only spans whose source `isLoggingSource`, so a span written without
     * it is dropped before any rule sees it — silently, which is exactly how a
     * scoring spec ends up asserting nothing.
     *
     * The `id` must be a UUIDv7 (`uuid7()`); the backend rejects a v4 outright
     * with "Span id must be a version 7 UUID".
     */
    async createSpan(args: {
      id: string;
      traceId: string;
      projectName: string;
      name: string;
      source: 'sdk' | 'experiment' | 'playground' | 'optimization';
      type?: 'general' | 'llm' | 'tool';
      input?: TraceJsonSection;
      output?: TraceJsonSection;
      startTime?: Date;
      endTime?: Date;
      model?: string;
      provider?: string;
      /**
       * The span's `usage` map, written through to the backend VERBATIM.
       *
       * This is the whole reason an LLM span is ever seeded here rather than
       * through `sdkClient.python.createNestedTrace`. The Python SDK normalises
       * whatever it is handed: a bare OTel usage key such as
       * `completion_tokens_details.reasoning_tokens` is re-emitted as
       * `original_usage.completion_tokens_details.reasoning_tokens`, so the
       * backend's bare-key fallback can never be reached through the bridge —
       * a seed aimed at the fallback would silently exercise the primary key
       * and pass for the wrong reason. Spans that really arrive with bare OTel
       * keys come from OTel ingestion, not from the SDK, and this raw write is
       * the faithful stand-in for that producer.
       *
       * Separate from `totalEstimatedCost` below, and sending both is the
       * interesting case rather than a contradiction: a span that reports its
       * usage AND its own cost is what `SpanDAO.costOf` has to resolve in the
       * client's favour, and what `isManualCost` then protects from being
       * recomputed by a later update.
       */
      usage?: Record<string, number>;
      /**
       * `total_estimated_cost` — a cost the CLIENT is asserting, on the CREATE.
       *
       * The counterpart of `updateSpan`'s parameter of the same name, and
       * needed for the question that one cannot reach: `isManualCost` is
       * exactly "a stored cost with a blank version", so whether a later update
       * may recompute a span's cost is decided by what the CREATE stored. A
       * seed that could only send a client cost on the PATCH had to build that
       * state update-first, which is a different SQL path (`PARTIAL_INSERT`
       * rather than `UPDATE`) and so a different question.
       *
       * Sent whenever supplied, and `0` is a value this sends rather than
       * omits — the same rule `updateSpan` takes, and for the same reason: a
       * client cost of 0 is the deliberate free-tier case opik#9359 added, and
       * a parameter that treated it as "not supplied" could not express it.
       */
      totalEstimatedCost?: number;
      /** Renders the panel's Metadata section for this span. */
      metadata?: Record<string, unknown>;
      /**
       * Renders the panel's Error section for this span.
       *
       * `sdkClient.python.createNestedTrace` can set this on a trace but not on
       * one of its spans, and the trace panel's Error section is per-selected-
       * node — so a spec about what the Error section does when a span is
       * selected has to seed the span's error here.
       */
      errorInfo?: { exceptionType: string; message: string; traceback: string };
    }): Promise<string> {
      const now = new Date();
      await postSeedWrite('/v1/private/spans', `createSpan '${args.name}'`, {
        id: args.id,
        trace_id: args.traceId,
        project_name: args.projectName,
        name: args.name,
        type: args.type ?? 'general',
        source: args.source,
        start_time: (args.startTime ?? now).toISOString(),
        end_time: (args.endTime ?? now).toISOString(),
        ...(args.input === undefined ? {} : { input: args.input }),
        ...(args.output === undefined ? {} : { output: args.output }),
        ...(args.model === undefined ? {} : { model: args.model }),
        ...(args.provider === undefined ? {} : { provider: args.provider }),
        ...(args.usage === undefined ? {} : { usage: args.usage }),
        // `=== undefined`, never a truthiness test: a cost of 0 is a value this
        // parameter exists to be able to send. See its doc comment.
        ...(args.totalEstimatedCost === undefined
          ? {}
          : { total_estimated_cost: args.totalEstimatedCost }),
        ...(args.metadata === undefined ? {} : { metadata: args.metadata }),
        ...(args.errorInfo
          ? {
              error_info: {
                exception_type: args.errorInfo.exceptionType,
                message: args.errorInfo.message,
                traceback: args.errorInfo.traceback,
              },
            }
          : {}),
      });
      return args.id;
    },

    /**
     * Create an optimization run row directly. Seeding the row rather than
     * launching a real run keeps the trial-scoping tests deterministic and
     * LLM-free — the thing under test is which traces a trial's Logs overlay
     * lists, which has nothing to do with how the optimizer got there.
     */
    async createOptimization(args: {
      id: string;
      name: string;
      datasetName: string;
      projectName: string;
      objectiveName: string;
      status?: 'completed' | 'running';
      /**
       * The Studio payload the run was launched from. Only a row that carries
       * one is rerunnable — `NewRunSidebar` ignores an optimization whose
       * `studio_config` is absent, so a fixture seeding a rerun must set it.
       */
      studioConfig?: StudioConfigSeed;
    }): Promise<string> {
      await opik.api.optimizations.createOptimization({
        id: args.id,
        name: args.name,
        datasetName: args.datasetName,
        projectName: args.projectName,
        objectiveName: args.objectiveName,
        status: args.status ?? 'completed',
        ...(args.studioConfig ? { studioConfig: args.studioConfig } : {}),
      });
      return args.id;
    },

    /**
     * Every model id the deployment's LLM registry serves, across all
     * providers.
     *
     * The endpoint answers a map of provider → models, which is the shape the
     * model pickers are built from. Flattened to ids here because the question
     * a caller has is almost always "can this deployment serve X at all" —
     * and the answer must not depend on which provider would serve it.
     *
     * Not on the pinned SDK (no generated method for `/llm/models`), hence
     * `rawFetch` — which is also what gets the workspace and auth headers
     * right on a cloud deployment, unlike a hand-rolled request from a spec.
     */
    async listRegistryModelIds(): Promise<string[]> {
      const res = await rawFetch('GET', '/v1/private/llm/models');
      if (res.status !== 200) {
        throw new Error(`list registry models returned ${res.status}: ${res.message}`);
      }
      const byProvider = (res.json ?? {}) as Record<string, Array<{ id?: string }>>;
      return Object.values(byProvider).flatMap((models) =>
        (models ?? []).map((model) => model.id).filter((id): id is string => !!id),
      );
    },

    /**
     * An optimization's stored Studio payload, read back from the server.
     *
     * A fixture that seeds a `studio_config` cannot verify it through the
     * create call: the write answers 204 with no body, and the backend enriches
     * the config on the way in. So a spec whose premise is "this run was saved
     * holding model X with parameters Y" has to read it back, or a payload the
     * backend silently dropped would leave every later assertion vacuous.
     */
    async getOptimizationStudioConfig(
      optimizationId: string,
    ): Promise<StudioConfigSeed | undefined> {
      const optimization = await opik.api.optimizations.getOptimizationById(optimizationId);
      // The read and write shapes are field-for-field identical (the SDK
      // camel-cases both), so the seed type doubles as the read type — there is
      // no second shape here to drift from it.
      return optimization.studioConfig as StudioConfigSeed | undefined;
    },

    /**
     * Create an experiment row directly, optionally as a trial of an
     * optimization (`type: 'trial'` + `optimizationId`) — the shape the
     * Optimization run page's Trials tab lists.
     */
    async createExperiment(args: {
      id: string;
      name: string;
      datasetName: string;
      projectName: string;
      type?: 'regular' | 'trial' | 'mini-batch';
      optimizationId?: string;
      /**
       * Trial rows are grouped and numbered from `metadata.candidate_id` and
       * `metadata.step_index` (step 0 is the run's baseline, which is not a
       * numbered trial), so a fixture that needs a specific trial to render has
       * to set them.
       */
      metadata?: Record<string, unknown>;
      /**
       * Prompt VERSION ids this experiment was run from — what puts it on a
       * prompt's Experiments tab, which queries by prompt rather than by
       * project. Version ids, not prompt ids: the link table stores the commit
       * the run used, and a prompt id here silently links nothing.
       */
      promptVersionIds?: string[];
      /**
       * `evaluation_method`, which decides which SIDEBAR the compare route's
       * Items tab mounts: `isTestSuiteExperiment` reads it off the first
       * experiment, and `evaluation_suite` selects `TestSuiteExperimentPanel`
       * over `CompareExperimentsPanel`.
       *
       * Sent through a raw POST rather than the typed SDK call below, which has
       * no field for it and would silently drop it — leaving the experiment on
       * the default `dataset` method and the route rendering the other panel
       * entirely. Reaching the suite panel any other way means running a real
       * test suite, which judges its assertions with an LLM and so is neither
       * deterministic nor free.
       */
      evaluationMethod?: 'dataset' | 'evaluation_suite';
      /**
       * The experiment's lifecycle status.
       *
       * `ExperimentStatus.fromString` defaults an unrecognised or absent value
       * to `completed`, so "running" is only reachable by sending it — and it
       * is what a seed wants when the experiment must look like one still being
       * written to. Like `evaluationMethod`, the pinned SDK has no field for
       * it, so setting either takes the raw write.
       *
       * `failed` is the member opik#9211's regen added to `ExperimentStatus`,
       * and it is in the union for the same reason the other three are: the
       * only way to ask a client whether it can read a status is to store one.
       * It is not reachable by seeding a run that fails, either — a run whose
       * items all error still has to be waited out, and what it lands on is
       * the product's decision rather than the seed's.
       */
      status?: 'running' | 'completed' | 'cancelled' | 'failed';
      /**
       * The dataset VERSION this experiment ran against —
       * `DatasetVersionRef.id`, the version's own row id, NOT its
       * `versionHash`. Sending the hash here is accepted-looking and wrong: the
       * column is a UUID, so a hash is rejected outright, and a run that
       * silently omitted the field is linked to whatever is latest instead.
       *
       * Omitted rather than nulled when absent, because absent is a distinct
       * state the backend acts on: "If not provided at creation, experiment
       * will be automatically linked to the latest version" (`Experiment.java`).
       * That default is why a fixture pinning a version must read the link back
       * before asserting anything about a version-scoped query — an ignored pin
       * leaves every experiment on `latest`, where a scoped read and an
       * unscoped one answer the same rows and the scoping assertion cannot
       * fail.
       */
      datasetVersionId?: string;
    }): Promise<string> {
      if (args.evaluationMethod !== undefined || args.status !== undefined) {
        await postSeedWrite(
          '/v1/private/experiments',
          `create experiment ${args.name}`,
          {
            id: args.id,
            name: args.name,
            dataset_name: args.datasetName,
            project_name: args.projectName,
            ...(args.evaluationMethod === undefined
              ? {}
              : { evaluation_method: args.evaluationMethod }),
            ...(args.status === undefined ? {} : { status: args.status }),
            ...(args.type ? { type: args.type } : {}),
            ...(args.optimizationId ? { optimization_id: args.optimizationId } : {}),
            ...(args.metadata ? { metadata: args.metadata } : {}),
            ...(args.promptVersionIds?.length
              ? { prompt_versions: args.promptVersionIds.map((id) => ({ id })) }
              : {}),
            ...(args.datasetVersionId === undefined
              ? {}
              : { dataset_version_id: args.datasetVersionId }),
          },
        );
        return args.id;
      }
      await opik.api.experiments.createExperiment({
        id: args.id,
        name: args.name,
        datasetName: args.datasetName,
        projectName: args.projectName,
        ...(args.type ? { type: args.type } : {}),
        ...(args.optimizationId ? { optimizationId: args.optimizationId } : {}),
        ...(args.metadata ? { metadata: args.metadata } : {}),
        ...(args.promptVersionIds?.length
          ? { promptVersions: args.promptVersionIds.map((id) => ({ id })) }
          : {}),
        ...(args.datasetVersionId === undefined
          ? {}
          : { datasetVersionId: args.datasetVersionId }),
      });
      return args.id;
    },

    /**
     * `GET /v1/private/experiments/groups/aggregations` — the per-group
     * statistics the Experiments table renders on its GROUP rows (opik#9374).
     *
     * This is the read behind the aggregation cells, and it is a separate call
     * from the experiments listing: the list answers rows, this answers the
     * numbers above them. `GeneralDatasetsTab` puts it into the table as
     * `meta.aggregationMap` keyed by group row id, and every `aggregatedCell`
     * renders out of that map and nothing else — so what this returns IS what a
     * group row says, and a spec comparing a rendered cell against it is
     * comparing the two halves of one claim rather than restating the UI.
     *
     * Two things about the shape are load-bearing, and both are kept verbatim:
     *
     *  - The response is keyed by GROUP VALUE, which for the default grouping
     *    is the dataset id. `label` beside it is the dataset's name.
     *  - An aggregate with nothing to report is ABSENT, not zero. A group whose
     *    experiments carry no priced span has no `total_estimated_cost_avg`
     *    key, which is exactly why its rendered cost cell is blank rather than
     *    a dash. A helper that defaulted it to 0 would erase the distinction
     *    this is read for, so `ExperimentGroupAggregations` keeps every field
     *    optional and a caller that needs one must assert it.
     *
     * `groups` is passed as the frontend serialises it, because the parameter is
     * not a field list: `GroupingFactory.newGrouping` parses the whole JSON
     * array and a differently-shaped one is a 400. `DEFAULT_EXPERIMENT_GROUPS`
     * is the default the page itself sends.
     */
    async getExperimentGroupAggregations(args: {
      projectId: string;
      /** The `groups` array, already JSON. Defaults to the page's own default. */
      groups?: string;
      /** `types`, as JSON. Defaults to `["regular"]`, which is what the page sends. */
      types?: string;
    }): Promise<Record<string, ExperimentGroupAggregationsEntry>> {
      const query = new URLSearchParams({
        project_id: args.projectId,
        groups: args.groups ?? DEFAULT_EXPERIMENT_GROUPS,
        types: args.types ?? JSON.stringify(['regular']),
      });
      const { status, message, json } = await rawFetch(
        'GET',
        '/v1/private/experiments/groups/aggregations',
        { query },
      );
      if (status !== 200) {
        throw new Error(
          `GET /v1/private/experiments/groups/aggregations (project ${args.projectId}) -> ` +
            `${status}: ${message}`,
        );
      }
      const content = (json as { content?: unknown } | null)?.content;
      if (content === null || typeof content !== 'object') {
        throw new Error(
          `GET /v1/private/experiments/groups/aggregations (project ${args.projectId}) answered ` +
            `200 with no 'content' object (body: ${JSON.stringify(json)}) — an absent envelope ` +
            'must not be read as "this project has no groups".',
        );
      }
      const out: Record<string, ExperimentGroupAggregationsEntry> = {};
      for (const [groupValue, node] of Object.entries(content as Record<string, unknown>)) {
        const entry = (node ?? {}) as Record<string, unknown>;
        const aggregations = (entry.aggregations ?? {}) as Record<string, unknown>;
        const duration = (aggregations.duration ?? null) as Record<string, unknown> | null;
        const num = (v: unknown): number | undefined =>
          typeof v === 'number' ? v : undefined;
        out[groupValue] = {
          label: typeof entry.label === 'string' ? entry.label : null,
          experimentCount: num(aggregations.experiment_count),
          traceCount: num(aggregations.trace_count),
          totalEstimatedCost: num(aggregations.total_estimated_cost),
          totalEstimatedCostAvg: num(aggregations.total_estimated_cost_avg),
          durationP50: duration ? num(duration.p50) : undefined,
          durationP90: duration ? num(duration.p90) : undefined,
          durationP99: duration ? num(duration.p99) : undefined,
          feedbackScores: toScoreAverages(
            aggregations.feedback_scores,
            `GET /v1/private/experiments/groups/aggregations group '${groupValue}'`,
          ),
        };
      }
      return out;
    },

    /**
     * `GET /v1/private/experiments/groups` — the group TREE the Experiments
     * table renders its group rows from (opik#9374).
     *
     * The sibling of `getExperimentGroupAggregations`: that one answers the
     * numbers on a group row, this one answers which group rows exist at all.
     * `GeneralDatasetsTab` fires both on every load of the page's default
     * state, and opik#9492 newly gated BOTH behind `EXPERIMENT_VIEW` — so a
     * spec about that state has to drive both, not just the one whose numbers
     * it compares.
     *
     * Returns the status rather than throwing on it, unlike every other read
     * here. The subject is the status: a permission-gated endpoint answering
     * 200 for a permitted caller is the claim, and a helper that threw would
     * turn "the gate named a permission nobody holds" into a seeding error
     * attributed to the fixture rather than an assertion failure that names the
     * endpoint. `groups` is still parsed so the same call can say the rows are
     * the right ones.
     */
    async getExperimentGroups(args: {
      projectId: string;
      /** The `groups` array, already JSON. Defaults to the page's own default. */
      groups?: string;
      /** `types`, as JSON. Defaults to `["regular"]`, which is what the page sends. */
      types?: string;
    }): Promise<ExperimentGroupsResponse> {
      const query = new URLSearchParams({
        project_id: args.projectId,
        groups: args.groups ?? DEFAULT_EXPERIMENT_GROUPS,
        types: args.types ?? JSON.stringify(['regular']),
      });
      const { status, message, json } = await rawFetch(
        'GET',
        '/v1/private/experiments/groups',
        { query },
      );
      const content = (json as { content?: unknown } | null)?.content;
      if (content === null || content === undefined || typeof content !== 'object') {
        return { status, message, groups: null };
      }
      const groups: Record<string, string | null> = {};
      for (const [groupValue, node] of Object.entries(content as Record<string, unknown>)) {
        const entry = (node ?? {}) as Record<string, unknown>;
        groups[groupValue] = typeof entry.label === 'string' ? entry.label : null;
      }
      return { status, message, groups };
    },

    /**
     * Link existing traces to an experiment. This is what puts a trace inside an
     * experiment's scope, and therefore what the entity-scoped Logs views read.
     */
    async createExperimentItems(
      items: Array<{
        experimentId: string;
        datasetItemId: string;
        traceId: string;
        /**
         * The project the ITEM names, which is not necessarily where its trace
         * was logged.
         *
         * `ExperimentItemService` fills `experiment_items.project_id` from the
         * trace only when the item named no project of its own, so the two can
         * legitimately disagree — and the compare read derives the projects it
         * prunes traces, spans and comments by from the TRACES table rather
         * than from that denormalized column. Setting this is the only way to
         * seed the disagreement and show which of the two the read uses.
         */
        projectName?: string;
      }>,
    ): Promise<void> {
      // The typed SDK call has no `projectName`, so an item that needs one
      // goes through the raw write — sending it via the typed call would
      // silently drop it, and the seed would be the very thing it is not
      // supposed to be: an item whose named project agrees with its trace's.
      if (items.some((item) => item.projectName !== undefined)) {
        await postSeedWrite(
          '/v1/private/experiments/items',
          `createExperimentItems of ${items.length}`,
          {
            experiment_items: items.map((item) => ({
              experiment_id: item.experimentId,
              dataset_item_id: item.datasetItemId,
              trace_id: item.traceId,
              ...(item.projectName === undefined ? {} : { project_name: item.projectName }),
            })),
          },
          204,
        );
        return;
      }
      await opik.api.experiments.createExperimentItems({ experimentItems: items });
    },

    getOptimization: localGetOptimization,

    /**
     * `GET /v1/private/optimizations?project_id=…` — the read behind the
     * Optimization runs list, including each run's rolled-up cost.
     *
     * Separate from `getOptimization` because the list and the by-id read are
     * two different projections over the same aggregate and are allowed to
     * disagree: `getById` always takes the FIND path, while the list can fall
     * through to the no-experiments projection. A spec that asserts a cost
     * wants to pin BOTH, so both have to be readable.
     */
    async listOptimizations(args: { projectId: string }): Promise<OptimizationRef[]> {
      const page = await opik.api.optimizations.findOptimizations({
        projectId: args.projectId,
        page: 1,
        size: 100,
      });
      return (page.content ?? []).map(toOptimizationRef);
    },

    /**
     * `POST` or `PUT /v1/private/optimizations` with a hand-built body, status
     * and message kept.
     *
     * Both verbs run `StudioModelParameters.validate` on the `studio_config`
     * and both answer 201, which is the whole reason this exists: the allowlist
     * (opik#9245) guards the create path and the upsert path separately, so a
     * spec that only replayed one would say nothing about the other — and a
     * rerun saves through the upsert.
     *
     * Raw rather than through the pinned SDK, for the same reason `writeAlert`
     * is: the REFUSALS are the contract. The typed client raises on any non-2xx
     * and discards the body, but the 400's message is what names the key that
     * was refused, and "rejected for the wrong reason" is indistinguishable
     * from "rejected" without it.
     *
     * `studioConfig` is `unknown` on purpose. Its whole point is to carry a
     * payload captured verbatim off the real form, plus deliberately invalid
     * variants of it; typing it as `StudioConfigSeed` would make the negative
     * cases — a parameter key the runner does not pass on, a
     * `custom_parameters` entry that picks a destination — unexpressible
     * without a cast at every call site.
     */
    async writeOptimizationRaw(
      method: 'POST' | 'PUT',
      body: {
        id: string;
        name: string;
        datasetName: string;
        projectName: string;
        objectiveName: string;
        studioConfig: unknown;
      },
    ): Promise<RawApiResult> {
      const { status, message, location } = await rawFetch(
        method,
        '/v1/private/optimizations',
        {
          body: {
            id: body.id,
            name: body.name,
            dataset_name: body.datasetName,
            project_name: body.projectName,
            objective_name: body.objectiveName,
            status: 'initialized',
            studio_config: body.studioConfig,
          },
        },
      );
      return { status, message, location };
    },

    /**
     * One PAGE of the same read, with the envelope kept.
     *
     * Separate from `listOptimizations` rather than a pair of optional
     * arguments on it: that one promises "every run in the project" and its
     * callers rely on it, while the question here is what ONE page says — and
     * `total` is part of the answer. opik#9252 moved the `LIMIT` inside the
     * `optimization_final` CTE that feeds every per-run aggregate, so a run's
     * `numTrials` and `totalOptimizationCost` are now computed over a window
     * the page size chooses. That makes page size an input to a money number,
     * which a spec can only pin by reading the same run at several sizes.
     *
     * `total` is read as `null` when absent rather than defaulted to 0, for the
     * same reason `totalOptimizationCost` is: an envelope that carried no count
     * and a project with no runs are different answers.
     */
    async listOptimizationsPage(args: {
      projectId: string;
      page: number;
      size: number;
    }): Promise<OptimizationPageRef> {
      const page = await opik.api.optimizations.findOptimizations({
        projectId: args.projectId,
        page: args.page,
        size: args.size,
      });
      return {
        total: page.total ?? null,
        content: (page.content ?? []).map(toOptimizationRef),
      };
    },

    async pollOptimizationStatus(
      optimizationId: string,
      target: OptimizationStatus,
      opts: PollOptimizationStatusOpts = {},
    ): Promise<OptimizationRef> {
      return pollOptimizationStatus(localGetOptimization, optimizationId, target, opts);
    },

    async deleteOptimization(id: string): Promise<void> {
      try {
        await opik.api.optimizations.deleteOptimizationsById({ ids: [id] });
      } catch (err) {
        if (isNotFoundError(err)) return;
        throw err;
      }
    },

    /**
     * The `environment` a TRACE or a SPAN was stored under, read straight off
     * `GET /v1/private/{traces,spans}/{id}`.
     *
     * Three answers, and the whole point of this read is that they are three
     * rather than two:
     *
     *  - **a non-empty string** — the environment resolved and was stored;
     *  - **`''`** — the field is PRESENT and empty, which is how the backend
     *    records "I saw an environment attribute and refused it". A value over
     *    150 characters lands here (`OpenTelemetryMapper` skips it rather than
     *    truncating), and so would a future refusal for any other reason;
     *  - **`null`** — the response carried NO `environment` field at all.
     *
     * Collapsing the last two would make the over-long case unassertable:
     * "unset" and "the field went away" are the same thing to a `?? null`, and
     * a build that silently stopped returning the field would read as a correct
     * refusal. The distinction also survives the opposite regression — a
     * truncated 150-character value is a non-empty string and so fails an
     * assertion that expects `''`, which a `toBeFalsy()` would not catch.
     *
     * Not folded into `getTracePayload`/`getSpanPayload`: both are built from
     * the pinned SDK's own response types, which do not carry `environment` at
     * all, and widening their interfaces would make every existing construction
     * of them state a field none of their callers read.
     */
    async readEntityEnvironment(args: {
      kind: 'trace' | 'span';
      id: string;
    }): Promise<string | null> {
      const path = args.kind === 'trace' ? 'traces' : 'spans';
      const { status, message, json } = await rawFetch('GET', `/v1/private/${path}/${args.id}`);
      if (status !== 200) {
        throw new Error(
          `readEntityEnvironment(${args.kind} ${args.id}): expected 200, got ${status}: ${message}`,
        );
      }
      const body = (json ?? {}) as Record<string, unknown>;
      if (!('environment' in body)) return null;
      const value = body.environment;
      if (typeof value !== 'string') {
        throw new Error(
          `readEntityEnvironment(${args.kind} ${args.id}): 'environment' was present but not a ` +
            `string (${JSON.stringify(value)}) — the empty-string refusal and a missing field are ` +
            'the two answers this read exists to separate, and a third shape means neither.',
        );
      }
      return value;
    },

    /**
     * The workspace's environment registry — `GET /v1/private/environments`,
     * the list the Logs tabs' environment dropdown is built from.
     *
     * Workspace-scoped, and auto-populated: the backend registers a name the
     * first time a trace is written carrying it. A fixture that seeds traces
     * under a new environment therefore has to poll this (the registration is
     * asynchronous) and delete what it caused to exist — environments cascade
     * with neither a project nor the run-prefix sweep in `global-teardown.ts`.
     */
    async listEnvironments(): Promise<EnvironmentRef[]> {
      const { status, message, json } = await rawFetch('GET', '/v1/private/environments');
      if (status !== 200) {
        throw new Error(`listEnvironments(): expected 200, got ${status}: ${message}`);
      }
      const content = (json as { content?: unknown } | null)?.content;
      if (!Array.isArray(content)) {
        throw new Error("listEnvironments(): 200 response carried no 'content' array.");
      }
      return content.map((raw) => {
        const env = raw as { id?: unknown; name?: unknown };
        return { id: String(env.id ?? ''), name: String(env.name ?? '') };
      });
    },

    /**
     * `POST /v1/private/environments/delete` — the only way an environment
     * leaves the workspace.
     *
     * Takes ids a caller resolved from {@link listEnvironments} by name, so a
     * fixture can delete the names it registered and nothing else: the
     * workspace is shared, and sweeping by anything looser would take
     * environments another run (or a human) is relying on.
     */
    async deleteEnvironments(ids: string[]): Promise<void> {
      if (ids.length === 0) return;
      const { status, message } = await rawFetch('POST', '/v1/private/environments/delete', {
        body: { ids },
      });
      if (status !== 204 && status !== 200) {
        throw new Error(
          `deleteEnvironments(${ids.join(', ')}): expected 204, got ${status}: ${message}`,
        );
      }
    },

    async getAnnotationQueue(id: string): Promise<AnnotationQueueDetail | null> {
      try {
        const q = await opik.api.annotationQueues.getAnnotationQueueById(id);
        return {
          id: String(q.id),
          name: q.name,
          itemsCount: q.itemsCount ?? 0,
          reviewers: (q.reviewers ?? []).map((r) => ({
            username: r.username ?? '',
            itemsScored: r.status ?? 0,
          })),
        };
      } catch (err) {
        if (isNotFoundError(err)) return null;
        throw err;
      }
    },

    /**
     * The fields the create/edit queue dialog writes, read straight off
     * `GET /v1/private/annotation-queues/{id}`.
     *
     * A sibling of {@link getAnnotationQueue} rather than more fields on it:
     * that one answers "does this queue exist and how far along is it", which
     * is what the listing and scoring specs ask, and it reads through the typed
     * SDK. This answers "is this queue configured the way the form said", which
     * needs `project_id`, `scope` and `instructions` — none of which the pinned
     * SDK's queue type declares, so a read through the typed client would drop
     * them and present a queue that stored nothing exactly like one that stored
     * everything (the same reason `getAnnotationQueueAutomation` uses
     * `rawFetch`).
     *
     * `instructions` is `null` only when the key is genuinely absent or stored
     * as null, never defaulted to `''`: "the dialog saved no instructions" and
     * "the dialog saved an empty string" are different answers, and a
     * round-trip assertion over the value the form typed must not be satisfied
     * by the one a defaulting read invented.
     */
    async getAnnotationQueueForm(id: string): Promise<{
      name: string;
      projectId: string;
      scope: string;
      instructions: string | null;
      /**
       * `annotators_per_item`, or `null` when the queue carries none.
       *
       * Nullable rather than defaulted to 1 because the ceiling is what decides
       * whether an item reads Reviewed or Completed: a queue that silently
       * stored no ceiling would, under a defaulting read, be indistinguishable
       * from one configured for a single annotator — and the second is the
       * state in which "the item is not Completed yet" can never hold.
       */
      annotatorsPerItem: number | null;
      /** The score names the reviewer flow offers, or `null` when absent. */
      feedbackDefinitionNames: string[] | null;
    }> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/annotation-queues/${id}`,
      );
      if (status !== 200) {
        throw new Error(
          `getAnnotationQueueForm('${id}'): expected 200, got ${status}: ${message}`,
        );
      }
      const raw = json as {
        name?: unknown;
        project_id?: unknown;
        scope?: unknown;
        instructions?: unknown;
        annotators_per_item?: unknown;
        feedback_definition_names?: unknown;
      } | null;
      if (typeof raw?.name !== 'string' || typeof raw.project_id !== 'string') {
        throw new Error(
          `getAnnotationQueueForm('${id}'): the queue answered no string name/project_id ` +
            `(got name=${typeof raw?.name}, project_id=${typeof raw?.project_id}).`,
        );
      }
      return {
        name: raw.name,
        projectId: raw.project_id,
        scope: typeof raw.scope === 'string' ? raw.scope : '',
        instructions: typeof raw.instructions === 'string' ? raw.instructions : null,
        annotatorsPerItem:
          typeof raw.annotators_per_item === 'number' ? raw.annotators_per_item : null,
        feedbackDefinitionNames: Array.isArray(raw.feedback_definition_names)
          ? raw.feedback_definition_names.map((n) => String(n))
          : null,
      };
    },

    async deleteAnnotationQueue(id: string): Promise<void> {
      try {
        await opik.api.annotationQueues.deleteAnnotationQueueBatch({ ids: [id] });
      } catch (err) {
        if (isNotFoundError(err)) return;
        throw err;
      }
    },

    /**
     * Create an annotation queue, optionally with an automation block, and
     * report the status rather than throwing on it.
     *
     * Not `sdkClient.python.createAnnotationQueue`: the bridge's route seeds
     * traces and feedback definitions into a queue and has no `automation`
     * argument, and the automation block is the whole subject here. The id is
     * caller-supplied because creation answers 201 with no body.
     */
    async createAnnotationQueue(queue: AnnotationQueueWrite): Promise<RawApiResult> {
      if (queue.automation?.groups && queue.automation.filterGroups) {
        throw new Error(
          `createAnnotationQueue('${queue.name}'): pass either automation.groups (score ` +
            `conditions) or automation.filterGroups (raw filters), not both — merging them ` +
            `would decide the stored order behind the caller's back.`,
        );
      }
      const { status, message } = await rawFetch('POST', '/v1/private/annotation-queues', {
        body: {
          id: queue.id,
          project_id: queue.projectId,
          name: queue.name,
          scope: queue.scope,
          ...(queue.instructions === undefined ? {} : { instructions: queue.instructions }),
          ...(queue.annotatorsPerItem === undefined
            ? {}
            : { annotators_per_item: queue.annotatorsPerItem }),
          ...(queue.feedbackDefinitionNames
            ? { feedback_definition_names: queue.feedbackDefinitionNames }
            : {}),
          ...(queue.automation
            ? {
                automation: {
                  enabled: queue.automation.enabled,
                  ...(queue.automation.maxItemsInQueue === undefined
                    ? {}
                    : { max_items_in_queue: queue.automation.maxItemsInQueue }),
                  ...(queue.automation.groups
                    ? {
                        // Score conditions are written as the feedback_scores filters that replaced them.
                        filter_groups: queue.automation.groups.map((conditions) =>
                          conditions.map((condition) => ({
                            field: 'feedback_scores',
                            operator: condition.operator,
                            key: condition.scoreName,
                            value: String(condition.value),
                          })),
                        ),
                      }
                    : {}),
                  ...(queue.automation.filterGroups
                    ? {
                        // Verbatim: the caller's filters ARE the subject of a round-trip
                        // assertion, so nothing here may normalise a field, an operator or
                        // a value on the way out.
                        filter_groups: queue.automation.filterGroups.map((group) =>
                          group.map((filter) => ({
                            field: filter.field,
                            operator: filter.operator,
                            ...(filter.key === undefined ? {} : { key: filter.key }),
                            value: filter.value,
                          })),
                        ),
                      }
                    : {}),
                },
              }
            : {}),
        },
      });
      return { status, message };
    },

    /**
     * The automation block of one queue, or null when the queue carries none.
     *
     * Read through `rawFetch` because `automation` is new in this release and
     * the pinned SDK's queue type does not declare it — a read through the typed
     * client would drop the field and present a queue that stored nothing
     * exactly like one that stored everything.
     */
    async getAnnotationQueueAutomation(id: string): Promise<QueueAutomationRef | null> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/annotation-queues/${id}`,
      );
      if (status !== 200) {
        throw new Error(
          `getAnnotationQueueAutomation('${id}'): expected 200, got ${status}: ${message}`,
        );
      }
      const automation = (
        json as {
          automation?: {
            enabled?: boolean;
            max_items_in_queue?: number;
            filter_groups?: Array<Array<Record<string, unknown>>>;
          };
        }
      ).automation;
      if (automation == null) return null;
      if (typeof automation.enabled !== 'boolean') {
        throw new Error(
          `getAnnotationQueueAutomation('${id}'): automation carried no boolean 'enabled'.`,
        );
      }
      return {
        enabled: automation.enabled,
        maxItemsInQueue:
          typeof automation.max_items_in_queue === 'number' ? automation.max_items_in_queue : null,
        groups: (automation.filter_groups ?? []).map((group) =>
          group.map((condition) => {
            if (condition.field !== 'feedback_scores') {
              throw new Error(
                `getAnnotationQueueAutomation('${id}'): expected only feedback_scores filters, got '${String(condition.field)}'.`,
              );
            }
            // Checked rather than cast: an operator the enum does not define
            // means the server answered something no caller can act on, and a
            // blind cast would present it to `toEqual` as a plain mismatch
            // instead of naming what came back.
            const operator = String(condition.operator ?? '');
            if (operator !== '<' && operator !== '>' && operator !== '=') {
              throw new Error(
                `getAnnotationQueueAutomation('${id}'): unknown score condition operator '${operator}'.`,
              );
            }
            return {
              scoreName: String(condition.key ?? ''),
              operator,
              value: Number(condition.value),
            };
          }),
        ),
      };
    },

    /**
     * A queue's automation block with its filter groups read VERBATIM, or null
     * when the queue carries none.
     *
     * The sibling of {@link getAnnotationQueueAutomation}, which exists because
     * that one throws on any filter whose field is not `feedback_scores` — the
     * narrowing that made it a faithful reader of the score conditions it
     * replaced, and that makes it unable to see the `tags`, `number_of_messages`
     * or `usage.total_tokens` filters opik#9831 opened automation up to.
     *
     * Nothing here coerces: `value` stays the string the API answered (a reader
     * that turned `'0.8'` into `0.8` would make a round-trip assertion pass over
     * a build that rewrote the stored value), and `key` is omitted rather than
     * emptied when the filter carries none, so a whole-group `toEqual` is
     * comparing the API's own shape.
     *
     * Read through `rawFetch` for the same reason the score reader is: the
     * pinned SDK's queue type declares no `automation` at all, so a typed read
     * would present a queue that stored nothing exactly like one that stored
     * everything.
     */
    async getAnnotationQueueFilterAutomation(
      id: string,
    ): Promise<QueueFilterAutomationRef | null> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/annotation-queues/${id}`,
      );
      if (status !== 200) {
        throw new Error(
          `getAnnotationQueueFilterAutomation('${id}'): expected 200, got ${status}: ${message}`,
        );
      }
      const automation = (
        json as {
          automation?: {
            enabled?: boolean;
            max_items_in_queue?: number;
            filter_groups?: Array<Array<Record<string, unknown>>>;
          };
        }
      ).automation;
      if (automation == null) return null;
      if (typeof automation.enabled !== 'boolean') {
        throw new Error(
          `getAnnotationQueueFilterAutomation('${id}'): automation carried no boolean 'enabled'.`,
        );
      }
      const groups = automation.filter_groups;
      if (groups !== undefined && !Array.isArray(groups)) {
        throw new Error(
          `getAnnotationQueueFilterAutomation('${id}'): 'filter_groups' was present but not an ` +
            `array (got ${typeof groups}).`,
        );
      }
      return {
        enabled: automation.enabled,
        maxItemsInQueue:
          typeof automation.max_items_in_queue === 'number' ? automation.max_items_in_queue : null,
        filterGroups: (groups ?? []).map((group, groupIndex) =>
          group.map((filter, filterIndex) => {
            // Asserted rather than defaulted. A filter missing its field or
            // operator is a response no caller can act on, and `String(undefined)`
            // would hand `toEqual` the string 'undefined' to fail on instead of
            // naming which filter came back malformed.
            const { field, operator, key, value } = filter;
            if (typeof field !== 'string' || typeof operator !== 'string') {
              throw new Error(
                `getAnnotationQueueFilterAutomation('${id}'): filter_groups[${groupIndex}]` +
                  `[${filterIndex}] carried no string field/operator ` +
                  `(got field=${typeof field}, operator=${typeof operator}).`,
              );
            }
            if (typeof value !== 'string') {
              throw new Error(
                `getAnnotationQueueFilterAutomation('${id}'): filter_groups[${groupIndex}]` +
                  `[${filterIndex}] ('${field} ${operator}') answered a non-string value ` +
                  `(${typeof value}); the API stores filter values as strings.`,
              );
            }
            return {
              field,
              operator,
              // Absent and empty are different answers: an unkeyed filter omits
              // the key, and a keyed one that lost its key is a stored filter
              // that no longer names a score.
              ...(key === undefined ? {} : { key: String(key) }),
              value,
            };
          }),
        ),
      };
    },

    /**
     * Store (or clear) a queue's custom annotator view — the `annotator_view`
     * block opik#9079 added, through `PATCH /annotation-queues/{id}`.
     *
     * Written over `rawFetch` because the pinned SDK's queue types do not
     * declare `annotator_view` at all: a write through the typed client would
     * drop the field and report a queue that stored nothing exactly like one
     * that stored the view.
     *
     * The caller passes the `html` verbatim. There is no "delete" verb — the
     * backend's `serializeAnnotatorView` stores null for a blank `html`, so
     * `html: ''` is how a view is removed, and that asymmetry is itself worth a
     * spec rather than something to paper over here.
     */
    async setAnnotationQueueAnnotatorView(
      queueId: string,
      view: { html: string; kitVersion?: number; summary?: string },
    ): Promise<void> {
      const { status, message } = await rawFetch(
        'PATCH',
        `/v1/private/annotation-queues/${queueId}`,
        {
          body: {
            annotator_view: {
              html: view.html,
              ...(view.kitVersion === undefined ? {} : { kit_version: view.kitVersion }),
              ...(view.summary === undefined ? {} : { summary: view.summary }),
            },
          },
        },
      );
      if (status !== 204) {
        throw new Error(
          `setAnnotationQueueAnnotatorView('${queueId}'): expected 204, got ${status}: ${message}`,
        );
      }
    },

    /**
     * A queue's stored `annotator_view`, or null when it carries none.
     *
     * Read through `rawFetch` for the same reason the write is: the typed
     * client would silently drop the field. `null` means the key was genuinely
     * absent or stored as null — never a default, because "it read back as no
     * view at all" is one of the things a spec asserts.
     */
    async getAnnotationQueueAnnotatorView(
      queueId: string,
    ): Promise<{ html: string | null; kitVersion: number | null; summary: string | null } | null> {
      const { status, message, json } = await rawFetch(
        'GET',
        `/v1/private/annotation-queues/${queueId}`,
      );
      if (status !== 200) {
        throw new Error(
          `getAnnotationQueueAnnotatorView('${queueId}'): expected 200, got ${status}: ${message}`,
        );
      }
      const view = (json as { annotator_view?: unknown } | null)?.annotator_view;
      if (view === undefined || view === null) return null;
      const raw = view as { html?: unknown; kit_version?: unknown; summary?: unknown };
      return {
        html: typeof raw.html === 'string' ? raw.html : null,
        kitVersion: typeof raw.kit_version === 'number' ? raw.kit_version : null,
        summary: typeof raw.summary === 'string' ? raw.summary : null,
      };
    },

    /** Add traces or threads to a queue by id — the `manual` item source. */
    async addAnnotationQueueItems(queueId: string, ids: string[]): Promise<void> {
      const { status, message } = await rawFetch(
        'POST',
        `/v1/private/annotation-queues/${queueId}/items/add`,
        { body: { ids } },
      );
      if (status !== 204) {
        throw new Error(
          `addAnnotationQueueItems('${queueId}'): expected 204, got ${status}: ${message}`,
        );
      }
    },

    /**
     * `POST /v1/private/annotation-queues/{id}/items/delete` — take items back
     * out of a queue, the way the items table's own remove action does.
     *
     * The counterpart of `addAnnotationQueueItems`, and needed for a claim
     * neither adding nor reading can reach: that automation never RE-adds
     * something a reviewer removed on purpose. A queue that quietly re-filled
     * itself would make the remove action useless, and nothing about the
     * queue's own state would say so.
     */
    async removeAnnotationQueueItems(queueId: string, ids: string[]): Promise<void> {
      const { status, message } = await rawFetch(
        'POST',
        `/v1/private/annotation-queues/${queueId}/items/delete`,
        { body: { ids } },
      );
      if (status !== 204) {
        throw new Error(
          `removeAnnotationQueueItems('${queueId}'): expected 204, got ${status}: ${message}`,
        );
      }
    },

    /**
     * Queue membership for the given ids — the lookup the items table calls to
     * render its Source column.
     *
     * The status rides along because the contract under test is partly about
     * what the endpoint does with ids that are NOT in the queue (omit them and
     * still answer 200), so a caller asserts on the code as well as the rows.
     */
    async searchAnnotationQueueItems(
      queueId: string,
      ids: string[],
    ): Promise<RawApiResult & { items: AnnotationQueueItemRef[] }> {
      const { status, message, json } = await rawFetch(
        'POST',
        `/v1/private/annotation-queues/${queueId}/items/search`,
        { body: { ids } },
      );
      if (status !== 200) return { status, message, items: [] };

      const content = (json as { content?: Array<{ id?: string; source?: unknown }> }).content;
      if (!Array.isArray(content)) {
        throw new Error(
          `searchAnnotationQueueItems('${queueId}'): 200 response carried no 'content' array.`,
        );
      }
      return {
        status,
        message,
        items: content.map((item) => ({
          id: String(item.id ?? ''),
          source: typeof item.source === 'string' ? item.source : null,
        })),
      };
    },

    /**
     * Fetch the studio run's logs. The backend returns a presigned URL to a
     * gzipped log object (the optimizer subprocess stdout); this resolves it and
     * gunzips the content.
     *
     * `urlReachable` distinguishes two very different outcomes so tests can
     * assert precisely:
     *  - the backend must always return a `url` (it produced logs) — absence is
     *    a real failure the caller should assert on;
     *  - the object-store host may be unreachable *from the test runner* — on a
     *    local MinIO install the presigned URL uses the internal `minio:9000`
     *    hostname, resolvable only inside the compose network. That's an
     *    environment artifact, not a Studio defect, so the fetch failing is
     *    reported (urlReachable=false) rather than thrown.
     */
    async getOptimizationLogs(
      id: string,
    ): Promise<{ url: string | null; urlReachable: boolean; content: string | null }> {
      const meta = await opik.api.optimizations.getStudioOptimizationLogs(id);
      const url = meta.url ?? null;
      if (!url) return { url: null, urlReachable: false, content: null };
      try {
        const res = await fetch(url);
        if (!res.ok) return { url, urlReachable: false, content: null };
        const content = gunzipSync(Buffer.from(await res.arrayBuffer())).toString('utf8');
        return { url, urlReachable: true, content };
      } catch {
        return { url, urlReachable: false, content: null };
      }
    },
  };
}

/**
 * Fetches every page of a `{ content, size, total }`-shaped listing — a
 * single `size: 500` request silently drops anything past the 500th match,
 * which orphan/teardown sweeps must not do (`listAlertsWithPrefix` especially:
 * it has no server-side name filter, so its page holds every alert in the
 * workspace, not just `cuj-`-prefixed ones).
 */
async function fetchAllPages<T>(
  fetchPage: (page: number) => Promise<{ content?: T[]; total?: number }>,
  pageSize: number,
): Promise<T[]> {
  const all: T[] = [];
  for (let page = 1; ; page++) {
    const res = await fetchPage(page);
    const content = res.content ?? [];
    all.push(...content);
    if (content.length < pageSize || (res.total !== undefined && all.length >= res.total)) {
      return all;
    }
  }
}

/** The HTTP status the pinned SDK stamps on a thrown error, when it has one. */
function statusCodeOf(err: unknown): number | null {
  if (typeof err !== 'object' || err === null || !('statusCode' in err)) return null;
  const code = (err as { statusCode: unknown }).statusCode;
  return typeof code === 'number' ? code : null;
}

/**
 * Run an idempotent read, retrying a 5xx with a short backoff.
 *
 * The mirror image of `postSeedWrite`, for the same reason: the ingress in
 * front of a deployed environment answers 502 in short bursts, and a read that
 * gives up on the first one turns infrastructure noise into a test failure that
 * names the suite. A read is idempotent, so a retry cannot change any state.
 *
 * A persistent 5xx still throws — this hides a blip, not an outage. Applied
 * here to the span read only, because that is the read this change introduces;
 * whether the suite's other reads should get the same treatment is a call for
 * the estate's owners, not a decision to smuggle in with one spec.
 */
async function withReadRetry<T>(read: () => Promise<T>): Promise<T> {
  const backoffMs = [1_000, 3_000];
  for (let attempt = 0; ; attempt++) {
    try {
      return await read();
    } catch (err) {
      const status = statusCodeOf(err);
      if (status === null || status < 500 || attempt >= backoffMs.length) throw err;
      await new Promise((r) => setTimeout(r, backoffMs[attempt]));
    }
  }
}

/**
 * True when a read was refused by a rate limiter rather than failing.
 *
 * Matched on the status where the pinned SDK exposes one and on the message
 * otherwise, because the raw-fetch reads here report a refusal as a thrown
 * `Error` carrying the status text.
 *
 * The message match requires `429` to stand alone rather than merely occur, and
 * that is not pedantry: these messages quote ids and response bodies, and a
 * UUID with `429` somewhere in its hex would otherwise make every real 4xx look
 * like a rate limit. The callers stand off and retry on a true, so a
 * misclassified error is one that gets swallowed for the whole backoff and then
 * reported as something else. The forms that must still match are
 * `-> 429:` (the hand-rolled stream read), `got 429 after` (`postSeedWrite`)
 * and a trailing `status code 429` — all of them delimited.
 */
export function isRateLimitedError(err: unknown): boolean {
  if (typeof err === 'object' && err !== null && 'statusCode' in err) {
    if ((err as { statusCode: unknown }).statusCode === 429) return true;
  }
  const message = err instanceof Error ? err.message : String(err);
  return /(?:^|[^0-9A-Za-z])429(?:[^0-9A-Za-z]|$)/.test(message);
}

/**
 * Run an idempotent read, standing off and retrying when it is rate-limited.
 *
 * Distinct from `withReadRetry`, which hides a 5xx blip. A 429 is not a blip:
 * the spans listing is limited per workspace (`getSpans:{workspaceId}`), and a
 * spec that pages a population necessarily issues a burst of reads — on a
 * shared environment, alongside whatever else is running. Failing the test on
 * that reports an infrastructure budget as a paging defect.
 *
 * Only 429, and only for reads. A different error is a real one and must
 * surface immediately; a rate limit that outlasts the whole backoff still
 * throws, because at that point it is not a burst.
 */
async function withRateLimitRetry<T>(
  read: () => Promise<T>,
  /**
   * The stand-off ladder. The default suits a single spec's own burst; a caller
   * whose reads run inside an `expect.poll` wants a longer one, because
   * `expect.poll` does NOT swallow a throw — a 429 that outlasts the ladder
   * escapes and fails the test on the spot instead of being polled again.
   */
  backoffMs: number[] = [2_000, 5_000, 10_000, 20_000],
): Promise<T> {
  for (let attempt = 0; ; attempt++) {
    try {
      return await read();
    } catch (err) {
      if (!isRateLimitedError(err) || attempt >= backoffMs.length) throw err;
      await new Promise((r) => setTimeout(r, backoffMs[attempt]));
    }
  }
}

/**
 * One trace row — by-id or out of a project listing — as {@link TraceAggregates}.
 *
 * Shared by both readers so the two answers are directly comparable: a scoping
 * spec's whole claim is that the by-id read and the owning project's listing
 * agree, and two mappers could differ in exactly the place that matters (which
 * absent field becomes null, which number becomes a Number).
 *
 * `id` and `project_id` are required rather than mapped to `''`: a row the
 * server sent without either is not a trace this can describe, and an empty
 * string would compare unequal to a real project id and read as a scoping
 * failure. Everything else maps absent to null and never to a zero, an empty
 * list or a false — see {@link TraceAggregates}.
 */
function toTraceAggregates(row: unknown, describe: string): TraceAggregates {
  if (typeof row !== 'object' || row === null || Array.isArray(row)) {
    throw new Error(`${describe}: expected a trace object, got ${JSON.stringify(row)}`);
  }
  const t = row as Record<string, unknown>;
  const required = (key: string): string => {
    const value = t[key];
    if (typeof value !== 'string' || value === '') {
      throw new Error(
        `${describe}: '${key}' came back as ${JSON.stringify(value)} — a trace row ` +
          'without it cannot be attributed to a project at all.',
      );
    }
    return value;
  };
  const numberOrNull = (value: unknown): number | null =>
    value === undefined || value === null ? null : Number(value);
  const scores = (value: unknown): Array<{ name: string; value: number }> | null =>
    value === undefined || value === null
      ? null
      : (value as Array<{ name?: unknown; value?: unknown }>).map((score) => ({
          name: String(score.name ?? ''),
          value: Number(score.value),
        }));
  return {
    id: required('id'),
    name: typeof t.name === 'string' ? t.name : '',
    projectId: required('project_id'),
    totalEstimatedCost: numberOrNull(t.total_estimated_cost),
    usage: (t.usage as Record<string, number> | undefined) ?? null,
    spanCount: numberOrNull(t.span_count),
    llmSpanCount: numberOrNull(t.llm_span_count),
    hasToolSpans: typeof t.has_tool_spans === 'boolean' ? t.has_tool_spans : null,
    providers: (t.providers as string[] | undefined) ?? null,
    feedbackScores: scores(t.feedback_scores),
    spanFeedbackScores: scores(t.span_feedback_scores),
    comments:
      t.comments === undefined || t.comments === null
        ? null
        : (t.comments as Array<{ text?: unknown }>).map((comment) => String(comment.text ?? '')),
    guardrailsValidations:
      t.guardrails_validations === undefined || t.guardrails_validations === null
        ? null
        : (
            t.guardrails_validations as Array<{ span_id?: unknown; checks?: unknown }>
          ).map((validation) => ({
            spanId: String(validation.span_id ?? ''),
            checks: ((validation.checks ?? []) as Array<{ name?: unknown; result?: unknown }>).map(
              (check) => ({
                name: String(check.name ?? ''),
                result: check.result === undefined || check.result === null ? null : String(check.result),
              }),
            ),
          })),
  };
}

function isNotFoundError(err: unknown): boolean {
  return (
    typeof err === 'object' &&
    err !== null &&
    'statusCode' in err &&
    (err as { statusCode: number }).statusCode === 404
  );
}
