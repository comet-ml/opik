import { OpikClient } from "@/client/Client";
import { Dataset } from "../../dataset/Dataset";
import { DatasetVersion } from "../../dataset/DatasetVersion";
import { Experiment } from "../../experiment/Experiment";
import { BaseMetric } from "../metrics/BaseMetric";
import {
  EvaluationError,
  EvaluationResult,
  EvaluationScoreResult,
  EvaluationTask,
  EvaluationTestCase,
  EvaluationTestResult,
  ScoringKeyMappingType,
  TASK_ERROR_SCORE_NAME,
} from "../types";
import { logger } from "@/utils/logger";
import { EvaluateOptions } from "../evaluate";
import { validateRequiredArguments } from "../metrics/argumentsValidator";
import { Trace } from "@/tracer/Trace";
import { track, trackStorage } from "@/decorators/track";
import { EvaluationResultProcessor } from "../results";
import { DatasetItemData } from "../../dataset/DatasetItem";
import { ExperimentItemReferences } from "@/experiment";
import { SpanType } from "@/rest_api/api";
import { getSourceObjValue } from "@/utils/common";
import ora from "ora";
import type { ExecutionPolicy } from "../suite/types";
import { BaseSuiteEvaluator } from "../suite_evaluators/BaseSuiteEvaluator";

type ItemRunOutcome =
  | { kind: "success"; testResult: EvaluationTestResult }
  | { kind: "failure"; testResult: EvaluationTestResult; error: Error };

type DatasetOrVersion<T extends DatasetItemData> =
  | Dataset<T>
  | DatasetVersion<T>;

interface ProgressTracker {
  update(completedRuns: number): void;
  complete(elapsedSeconds: number): void;
  recordFailure(): void;
  reportErrors(errors: EvaluationError[]): void;
  restoreLogLevel(): void;
}

/**
 * A score that could not be computed. It is not a real 0: it is excluded from
 * averages and is neither logged on the trace nor sent as an assertion result.
 */
function failedScoreResult(
  name: string,
  reason: string,
): EvaluationScoreResult {
  return { name, value: 0, reason, scoringFailed: true };
}

/**
 * Extended options that include suite-specific fields.
 */
export type EvaluationEngineOptions<T = Record<string, unknown>> =
  EvaluateOptions<T> & {
    /** Explicit flag: engine runs in test suite mode. */
    suiteMode?: boolean;
    /** Suite execution policy (runsPerItem, passThreshold). When omitted, behaves as standard evaluate. */
    executionPolicy?: Required<ExecutionPolicy>;
    /** Pre-fetched dataset items to avoid duplicate API calls. */
    prefetchedItems?: (DatasetItemData & T & { id: string })[];
    /** Per-item metrics map. Key is dataset item ID, value is the metrics to use for that item. */
    itemMetricsMap?: Map<string, BaseMetric[]>;
    /** Per-item execution policy map. Key is dataset item ID, value is the resolved policy. */
    itemPolicyMap?: Map<string, Required<ExecutionPolicy>>;
    /** How often (in ms) to flush traces/spans to the backend during evaluation (default: 500). */
    flushIntervalMs?: number;
  };

/**
 * Core evaluation engine.
 *
 * Orchestrates dataset item evaluation: fetches items, runs the task per item
 * (potentially multiple times in suite mode), scores results, and writes
 * experiment references.
 *
 * In suite mode (`suiteMode: true`), each item may be executed multiple times
 * according to its execution policy, and each result receives a `trialId`.
 * In standard mode, each item is executed exactly once.
 */
export class EvaluationEngine<T = Record<string, unknown>> {
  private readonly client: OpikClient;
  private readonly dataset: DatasetOrVersion<
    T extends DatasetItemData ? T : DatasetItemData & T
  >;
  private readonly task: EvaluationTask<T>;
  private readonly scoringMetrics: BaseMetric[];
  private readonly projectName?: string;
  private readonly nbSamples?: number;
  private readonly scoringKeyMapping?: ScoringKeyMappingType;
  private readonly experiment: Experiment;
  private readonly suiteMode: boolean;
  private readonly executionPolicy?: Required<ExecutionPolicy>;
  private readonly prefetchedItems?: (DatasetItemData & T & { id: string })[];
  private readonly itemMetricsMap?: Map<string, BaseMetric[]>;
  private readonly itemPolicyMap?: Map<string, Required<ExecutionPolicy>>;
  private readonly taskThreads: number;
  private readonly flushIntervalMs: number;

  constructor(
    options: EvaluationEngineOptions<T>,
    client: OpikClient,
    experiment: Experiment,
  ) {
    this.client = client;
    this.dataset = options.dataset;
    this.experiment = experiment;
    this.task = options.task;
    this.scoringMetrics = options.scoringMetrics || [];
    this.projectName = options.projectName;
    this.nbSamples = options.nbSamples;
    this.scoringKeyMapping = options.scoringKeyMapping;
    this.suiteMode = options.suiteMode ?? false;
    this.executionPolicy = options.executionPolicy;
    this.prefetchedItems = options.prefetchedItems;
    this.itemMetricsMap = options.itemMetricsMap;
    this.itemPolicyMap = options.itemPolicyMap;
    this.taskThreads = options.taskThreads ?? 16;
    this.flushIntervalMs = options.flushIntervalMs ?? 500;
  }

  /**
   * Execute the evaluation process.
   *
   * 1. Fetch dataset items
   * 2. For each item, run the task (once in standard mode, N times in suite mode)
   * 3. Score each run, record experiment references
   * 4. Insert references and return aggregated results
   */
  public async execute(): Promise<EvaluationResult> {
    const items = await this.getDatasetItems();
    const totalRuns = this.calculateTotalRuns(items);
    const progress = this.createProgressTracker(items.length, totalRuns);
    const startTime = performance.now();

    // Periodically flush traces/spans so the UI shows progress during evaluation
    // instead of flushing after every single item run.
    const flushInterval = setInterval(() => {
      this.client.flush({ silent: true }).catch(() => {});
    }, this.flushIntervalMs);

    try {
      const testResults: EvaluationTestResult[] = [];
      const errors: EvaluationError[] = [];
      let completedRuns = 0;

      // Build flat list of all (item, runIndex) pairs
      const runQueue: {
        item: (typeof items)[number];
        metrics: BaseMetric[] | undefined;
        runIndex: number;
      }[] = [];
      for (const item of items) {
        const runsPerItem = this.getRunsPerItem(item);
        const metrics = this.getItemMetrics(item);
        for (let runIndex = 0; runIndex < runsPerItem; runIndex++) {
          runQueue.push({ item, metrics, runIndex });
        }
      }

      // Concurrency semaphore
      let running = 0;
      let nextIdx = 0;
      const concurrency = this.taskThreads;

      await new Promise<void>((resolve) => {
        const launchNext = () => {
          while (running < concurrency && nextIdx < runQueue.length) {
            const { item, metrics, runIndex } = runQueue[nextIdx++];
            running++;

            this.executeItemRun(item, metrics, runIndex)
              .then((outcome) => {
                testResults.push(outcome.testResult);
                if (outcome.kind === "failure") {
                  errors.push({
                    datasetItemId: item.id,
                    runIndex,
                    message: outcome.error.message,
                    error: outcome.error,
                  });
                  progress.recordFailure();
                }
              })
              .catch((error) => {
                // Unexpected engine errors (infrastructure failures)
                const errorMessage =
                  error instanceof Error ? error.message : String(error);
                errors.push({
                  datasetItemId: item.id,
                  runIndex,
                  message: errorMessage,
                  ...(error instanceof Error && { error }),
                });
                progress.recordFailure();
              })
              .finally(() => {
                running--;
                completedRuns++;
                progress.update(completedRuns);
                if (completedRuns === runQueue.length) {
                  resolve();
                } else {
                  launchNext();
                }
              });
          }

          if (runQueue.length === 0) {
            resolve();
          }
        };

        launchNext();
      });

      // Flush remaining scores and spans that were enqueued during scoring
      await this.client.flush();

      const elapsedSeconds = (performance.now() - startTime) / 1000;
      progress.complete(elapsedSeconds);
      progress.reportErrors(errors);

      return EvaluationResultProcessor.processResults(
        testResults,
        this.experiment,
        elapsedSeconds,
        errors,
      );
    } finally {
      clearInterval(flushInterval);
      progress.restoreLogLevel();
    }
  }

  private async getDatasetItems(): Promise<
    (DatasetItemData & T & { id: string })[]
  > {
    return (
      this.prefetchedItems ?? (await this.dataset.getItems(this.nbSamples))
    );
  }

  private calculateTotalRuns(items: { id: string }[]): number {
    const defaultRunsPerItem = this.executionPolicy?.runsPerItem ?? 1;

    if (this.itemPolicyMap) {
      return items.reduce((sum, item) => {
        const policy = this.itemPolicyMap!.get(item.id);
        return sum + (policy?.runsPerItem ?? defaultRunsPerItem);
      }, 0);
    }

    return items.length * defaultRunsPerItem;
  }

  private getRunsPerItem(item: { id: string }): number {
    return (
      this.itemPolicyMap?.get(item.id)?.runsPerItem ??
      this.executionPolicy?.runsPerItem ??
      1
    );
  }

  private getItemMetrics(item: { id: string }): BaseMetric[] | undefined {
    return this.itemMetricsMap?.get(item.id);
  }

  private createProgressTracker(
    totalItems: number,
    totalRuns: number,
  ): ProgressTracker {
    const savedLogLevel = logger.settings.minLevel;
    logger.settings.minLevel = 6;

    let failedRuns = 0;

    const spinnerLabel = this.suiteMode
      ? `Evaluating test suite (0/${totalRuns} runs across ${totalItems} items)`
      : `Evaluating dataset (0/${totalItems} items)`;
    const spinner = ora({ text: spinnerLabel }).start();

    const failSuffix = () => (failedRuns > 0 ? `, ${failedRuns} failed` : "");

    return {
      update: (completedRuns: number) => {
        spinner.text = this.suiteMode
          ? `Evaluating test suite (${completedRuns}/${totalRuns} runs across ${totalItems} items, ${Math.round((completedRuns / totalRuns) * 100)}%${failSuffix()})`
          : `Evaluating dataset (${completedRuns}/${totalItems} items, ${Math.round((completedRuns / totalItems) * 100)}%${failSuffix()})`;
      },
      complete: (elapsedSeconds: number) => {
        const message = this.suiteMode
          ? `Evaluation complete: ${totalRuns} runs across ${totalItems} items processed in ${elapsedSeconds.toFixed(2)}s`
          : `Evaluation complete: ${totalItems} items processed in ${elapsedSeconds.toFixed(2)}s`;

        if (failedRuns > 0) {
          spinner.warn(`${message} (${failedRuns} failed)`);
        } else {
          spinner.succeed(message);
        }
      },
      recordFailure: () => {
        failedRuns++;
      },
      reportErrors: (errors: EvaluationError[]) => {
        for (const err of errors) {
          logger.error(
            `Dataset item ${err.datasetItemId} (run ${err.runIndex}): ${err.message}`,
          );
        }
      },
      restoreLogLevel: () => {
        logger.settings.minLevel = savedLogLevel;
      },
    };
  }

  private async executeItemRun(
    datasetItem: DatasetItemData & T & { id: string },
    metrics: BaseMetric[] | undefined,
    runIndex: number,
  ): Promise<ItemRunOutcome> {
    const trace = this.client.trace({
      projectName: this.projectName,
      name: "evaluation_task",
      createdBy: "evaluation",
      source: "experiment",
      input: datasetItem,
    });
    trackStorage.enterWith({ trace });

    let taskOutput: Record<string, unknown>;
    let testCase: EvaluationTestCase;

    try {
      ({ testCase, taskOutput } = await this.runTask(datasetItem, trace));
    } catch (error) {
      const err = error instanceof Error ? error : new Error(String(error));
      trace.update({
        errorInfo: {
          message: err.message,
          exceptionType: err.name,
          traceback: err.stack ?? "",
        },
        endTime: new Date(),
      });

      // Best-effort: record the failed item so it appears in the experiment
      // view. If the insert itself fails, log and continue so the original
      // task error is never swallowed.
      try {
        await this.experiment.insert([
          new ExperimentItemReferences({
            datasetItemId: datasetItem.id,
            traceId: trace.data.id,
            projectName: trace.data.projectName,
          }),
        ]);
      } catch (insertError) {
        logger.warn(
          `Failed to record experiment item for failed task: ${insertError}`,
        );
      }

      return {
        kind: "failure",
        testResult: this.createFailedTestResult(
          datasetItem,
          trace,
          runIndex,
          err.message,
        ),
        error: err,
      };
    }

    trace.update({
      output: taskOutput,
      endTime: new Date(),
    });

    let testResult: EvaluationTestResult;
    try {
      // Commit experiment item to DB.
      await this.experiment.insert([
        new ExperimentItemReferences({
          datasetItemId: datasetItem.id,
          traceId: trace.data.id,
          projectName: trace.data.projectName,
        }),
      ]);

      testResult = await this.scoreTestCase(testCase, metrics, trace);
    } catch (error) {
      // Keep the item in the results: without a test result, a test suite
      // counts it as neither passed nor failed and can report a full pass.
      const err = error instanceof Error ? error : new Error(String(error));
      return {
        kind: "failure",
        testResult: this.createFailedTestResult(
          datasetItem,
          trace,
          runIndex,
          err.message,
          taskOutput,
        ),
        error: err,
      };
    }

    if (this.suiteMode) {
      testResult.trialId = runIndex;
      const itemPolicy = this.itemPolicyMap?.get(datasetItem.id);
      if (itemPolicy) {
        testResult.resolvedExecutionPolicy = itemPolicy;
      }
    }

    return { kind: "success", testResult };
  }

  private createFailedTestResult(
    datasetItem: DatasetItemData & T & { id: string },
    trace: Trace,
    runIndex: number,
    errorMessage: string,
    taskOutput: Record<string, unknown> = {},
  ): EvaluationTestResult {
    const failedResult: EvaluationTestResult = {
      testCase: {
        traceId: trace.data.id,
        datasetItemId: datasetItem.id,
        scoringInputs: this.prepareScoringInputs(datasetItem, taskOutput),
        taskOutput,
      },
      scoreResults: [failedScoreResult(TASK_ERROR_SCORE_NAME, errorMessage)],
    };

    if (this.suiteMode) {
      failedResult.trialId = runIndex;
      const itemPolicy = this.itemPolicyMap?.get(datasetItem.id);
      if (itemPolicy) {
        failedResult.resolvedExecutionPolicy = itemPolicy;
      }
    }

    return failedResult;
  }

  private async runTask(
    datasetItem: DatasetItemData & T & { id: string },
    trace: Trace,
  ): Promise<{
    testCase: EvaluationTestCase;
    taskOutput: Record<string, unknown>;
  }> {
    logger.debug(`Starting evaluation task on dataset item ${datasetItem.id}`);
    const taskOutput = await track(
      { name: "llm_task", type: SpanType.General },
      this.task,
    )(datasetItem);
    logger.debug(`Finished evaluation task on dataset item ${datasetItem.id}`);

    const scoringInputs = this.prepareScoringInputs(datasetItem, taskOutput);

    const testCase: EvaluationTestCase = {
      traceId: trace.data.id,
      datasetItemId: datasetItem.id,
      scoringInputs,
      taskOutput,
    };

    return { testCase, taskOutput };
  }

  private async scoreTestCase(
    testCase: EvaluationTestCase,
    metrics: BaseMetric[] | undefined,
    trace: Trace,
  ): Promise<EvaluationTestResult> {
    const effectiveMetrics = metrics ?? this.scoringMetrics;

    if (effectiveMetrics.length > 0) {
      return this.calculateScores(testCase, effectiveMetrics, trace);
    }

    return {
      testCase,
      scoreResults: [],
    };
  }

  @track({ name: "metrics_calculation", type: SpanType.General })
  private async calculateScores(
    testCase: EvaluationTestCase,
    metrics: BaseMetric[] | undefined,
    trace: Trace,
  ): Promise<EvaluationTestResult> {
    const scoreResults: EvaluationScoreResult[] = [];
    const { scoringInputs } = testCase;
    const effectiveMetrics = metrics ?? this.scoringMetrics;

    const assertionResults: EvaluationScoreResult[] = [];
    const feedbackScoreResults: EvaluationScoreResult[] = [];

    for (const metric of effectiveMetrics) {
      logger.debug(`Calculating score for metric ${metric.name}`);

      try {
        validateRequiredArguments(metric, scoringInputs);
        const metricResults = await metric.score(scoringInputs);
        const resultArray = Array.isArray(metricResults)
          ? metricResults
          : [metricResults];

        scoreResults.push(...resultArray);
        if (metric instanceof BaseSuiteEvaluator) {
          assertionResults.push(...resultArray);
        } else {
          feedbackScoreResults.push(...resultArray);
        }
      } catch (error) {
        const errorMessage =
          error instanceof Error ? error.message : String(error);
        logger.error(`Metric ${metric.name} failed: ${errorMessage}`);
        // Keep the failure visible in the results instead of dropping it.
        scoreResults.push(failedScoreResult(metric.name, errorMessage));
      }

      logger.debug(`Finished calculating score for metric ${metric.name}`);
    }

    feedbackScoreResults.forEach((score) =>
      trace.score({
        name: score.name,
        value: score.value,
        reason: score.reason,
        categoryName: score.categoryName,
      }),
    );

    const assertionProjectName = this.client.resolveProjectName(
      trace.data.projectName,
    );
    assertionResults.forEach((result) => {
      if (result.value !== 0 && result.value !== 1) {
        logger.warn(
          `Suite evaluator "${result.name}" returned non-binary value ${result.value}; coercing to "failed". BaseSuiteEvaluator.score() must return 0 or 1.`,
        );
      }
      this.client.traceAssertionResultsBatchQueue.create({
        entityId: trace.data.id,
        projectName: assertionProjectName,
        name: result.name,
        // TODO(OPIK-6256): switch to typed AssertionStatus once the SDK type lands.
        status: result.value === 1 ? "passed" : "failed",
        reason: result.reason,
        source: "sdk",
      });
    });

    return {
      testCase,
      scoreResults,
    };
  }

  private prepareScoringInputs(
    datasetItem: Record<string, unknown>,
    taskOutput: Record<string, unknown>,
  ): Record<string, unknown> {
    const combined = { ...datasetItem, ...taskOutput };

    if (!this.scoringKeyMapping) {
      return combined;
    }
    const mapped: Record<string, unknown> = { ...combined };

    for (const [targetKey, sourceKey] of Object.entries(
      this.scoringKeyMapping,
    )) {
      const value = getSourceObjValue(combined, sourceKey);

      if (value !== undefined) {
        mapped[targetKey] = value;
      }
    }

    return mapped;
  }
}
