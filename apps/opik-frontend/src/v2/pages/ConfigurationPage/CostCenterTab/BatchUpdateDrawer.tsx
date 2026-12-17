import React, {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import { EditorView } from "@codemirror/view";
import { jsonLanguage } from "@codemirror/lang-json";
import { Sheet, SheetContent, SheetDescription, SheetTopBar } from "@/ui/sheet";
import { Button } from "@/ui/button";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/ui/tabs";
import CodeMirror from "@/shared/CodeMirrorEditor/CodeMirrorEditor";
import { useCodemirrorTheme } from "@/hooks/useCodemirrorTheme";
import CodeSnippet from "@/shared/CodeSnippet/CodeSnippet";
import TimelineStep from "@/shared/TimelineStep/TimelineStep";
import useNavigationBlocker from "@/hooks/useNavigationBlocker";
import UploadField from "@/shared/UploadField/UploadField";
import { Alert, AlertDescription, AlertTitle } from "@/ui/alert";
import {
  BuiltInPrice,
  LITELLM_KEYS,
  LITELLM_RATE_KEYS,
  ModelPriceList,
  ModelPriceProblem,
  ModelPriceReplace,
  ModelPriceReplaceResult,
  builtInLookup,
  describeBatchProblem,
  describeReplaceResult,
  describeRowLimit,
  fieldsOf,
  isInformational,
  isOnRowOutside,
  parsePriceUpload,
  PRICE_FIELDS,
  priceColumnOf,
  summarizeBatch,
  toEditableField,
  CUSTOM_RATES_KEY,
  CUSTOM_RATE_UNITS_KEY,
  upsertMany,
  warningsOfUpload,
} from "@/lib/model-prices";
import useSaveModelPrices, {
  SAVE_FAILURE_TITLE,
  failureMessageOf,
} from "./useSaveModelPrices";
import ExpandableHint from "./ExpandableHint";
import SaveWarnings from "./SaveWarnings";

type BatchUpdateDrawerProps = {
  open: boolean;
  setOpen: (open: boolean) => void;
  list: ModelPriceList;
  builtIns: BuiltInPrice[];
};

const EXAMPLE_RATES = `,
    "custom_rates": { "clip_seconds": 0.002 },
    "custom_rate_units": { "clip_seconds": "second" }`;

const exampleOf = (customRatesEnabled: boolean) => `{
  "gpt-5": {
    "litellm_provider": "openai",
    "input_cost_per_token": 0.000001,
    "output_cost_per_token": 0.00001,
    "cache_read_input_token_cost": 0.000000125
  },
  "acme-finetune-v3": {
    "litellm_provider": "acme",
    "input_cost_per_token": 0.000002,
    "output_cost_per_token": 0.000008${customRatesEnabled ? EXAMPLE_RATES : ""}
  }
}`;

const JSON_KEYS = [
  "litellm_provider",
  ...PRICE_FIELDS.map((field) => LITELLM_KEYS[field]),
  "note",
];

const JSON_RATE_KEYS = [
  ...Object.keys(LITELLM_RATE_KEYS),
  CUSTOM_RATES_KEY,
  CUSTOM_RATE_UNITS_KEY,
];

const CSV_COLUMNS = [
  "model",
  "provider",
  ...PRICE_FIELDS.map(priceColumnOf),
  "priced_like",
  "note",
];

const FormatKeys: React.FC<{ keys: string[] }> = ({ keys }) => (
  <p className="flex flex-wrap gap-x-2 gap-y-1">
    {keys.map((key) => (
      <code key={key}>{key}</code>
    ))}
  </p>
);

const EDITOR_BASIC_SETUP = {
  lineNumbers: false,
  foldGutter: false,
  highlightActiveLine: false,
  highlightSelectionMatches: false,
};

const INSTALL_OPIK_PRICE_SKILL_COMMAND =
  "npx skills add comet-ml/opik-skills --skill opik-price";

const ASK =
  "Upload the model prices in ./acme-llm-contract.xlsx to my Opik organization. Show me what will change and any errors, then ask me to confirm before saving.";

const SKILL_STEPS = [
  "maps your columns to model, provider, prices in their original units, and notes;",
  "runs the same checks as this page and previews updates, new models, errors, and skipped rows in your agent;",
  "saves only after you confirm, using the list version so it cannot overwrite a colleague's edit;",
  "verifies the saved prices and reports updated, added, and skipped counts, or explains any failure;",
  "Preview, confirmation, and results stay in your agent.",
];

// Long enough for the second click of a double click on Preview to land on a disabled Save.
const SAVE_DELAY_MS = 700;

type Preview = {
  request: ModelPriceReplace;
  result: ModelPriceReplaceResult;
  uploaded: number;
  warnings: string[];
  notes: string[];
  nameNotes: string[];
};

const BatchUpdateDrawer: React.FC<BatchUpdateDrawerProps> = ({
  open,
  setOpen,
  list,
  builtIns,
}) => {
  // A toast would sit over this drawer's Save and Cancel buttons until it
  // closes, so a failed save is reported inside the drawer.
  const { send, isSaving } = useSaveModelPrices({ toastFailures: false });
  const [text, setText] = useState("");
  const [parseErrors, setParseErrors] = useState<string[]>([]);
  const [serverErrors, setServerErrors] = useState<string[]>([]);
  const [saveFailure, setSaveFailure] = useState<string>();
  const [preview, setPreview] = useState<Preview>();
  // The preview the save delay ran out for: a new preview isn't ready in the render that first shows it.
  const [readyFor, setReadyFor] = useState<Preview>();
  const isSaveReady = Boolean(preview) && readyFor === preview;
  const [tab, setTab] = useState("upload");
  const theme = useCodemirrorTheme({ editable: true });
  const textRef = useRef("");
  const previewRun = useRef(0);
  const resultsRef = useRef<HTMLDivElement>(null);

  const hasText = Boolean(text.trim());
  const customRatesEnabled = Boolean(list.custom_rates_enabled);

  const described = preview
    ? describeReplaceResult(
        preview.result,
        builtInLookup(builtIns),
        fieldsOf(list),
      )
    : undefined;
  const changeCount = described
    ? described.created.length + described.updated.length
    : 0;
  const isNothingToSave = Boolean(preview) && !changeCount;
  const hasUnsavedUpdate = hasText && !isNothingToSave;

  const { DialogComponent: discardDialog, confirmLeave } = useNavigationBlocker(
    {
      condition: hasUnsavedUpdate,
      title: "Discard this update?",
      description: "The prices you pasted or uploaded here aren't saved yet.",
      confirmText: "Discard",
      cancelText: "Keep editing",
      onLeave: () => setOpen(false),
      blockBrowserHistory: true,
    },
  );

  const requestClose = () =>
    hasUnsavedUpdate ? confirmLeave() : setOpen(false);

  const changeText = useCallback((value: string) => {
    textRef.current = value;
    previewRun.current += 1;
    setText(value);
    setParseErrors([]);
    setServerErrors([]);
    setSaveFailure(undefined);
    setPreview(undefined);
  }, []);

  useEffect(() => {
    if (!preview) return;
    const timer = setTimeout(() => setReadyFor(preview), SAVE_DELAY_MS);
    return () => clearTimeout(timer);
  }, [preview]);

  const hasResults = Boolean(
    preview || parseErrors.length || serverErrors.length || saveFailure,
  );
  useEffect(() => {
    if (!hasResults) return;
    resultsRef.current?.scrollIntoView({
      behavior: "smooth",
      block: "nearest",
    });
  }, [hasResults, preview, parseErrors, serverErrors, saveFailure]);

  const isJson = /^\s*[[{]/.test(text);
  // CodeMirror reconfigures the editor whenever extensions, basicSetup or
  // onChange is a new object, so these stay the same between keystrokes.
  const extensions = useMemo(
    () => [EditorView.lineWrapping, ...(isJson ? [jsonLanguage] : [])],
    [isJson],
  );

  const onFile = (file: File | undefined) => {
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => changeText(String(reader.result ?? ""));
    reader.readAsText(file);
  };

  const savedWarningsFor = async (
    warnings: ModelPriceProblem[],
    changedPositions: number[],
  ) => {
    if (!warnings.some((warning) => isOnRowOutside(warning, changedPositions)))
      return [];
    const saved = await send(upsertMany(list, []).request, true);
    return saved.kind === "previewed" ? saved.result.warnings : [];
  };

  const previewChanges = async () => {
    const run = (previewRun.current += 1);
    setSaveFailure(undefined);
    setParseErrors([]);
    setServerErrors([]);
    setPreview(undefined);
    const upload = parsePriceUpload(
      textRef.current,
      customRatesEnabled ? fieldsOf(list) : undefined,
      list.rows,
    );
    const batch = upsertMany(list, upload.rows);
    const { positions, changedPositions, duplicates } = batch;
    // A rate on a usage key with no field yet comes with that field; the request's fields are the whole list.
    const request = upload.newFields?.length
      ? {
          ...batch.request,
          fields: [...(list.fields ?? []), ...upload.newFields].map(
            toEditableField,
          ),
        }
      : batch.request;
    const rowLimit = describeRowLimit(list, request);
    const problems = [
      ...upload.errors,
      ...duplicates,
      ...(rowLimit ? [rowLimit] : []),
    ];
    if (problems.length) {
      setParseErrors(problems);
      return;
    }
    const outcome = await send(request, true);
    if (run !== previewRun.current) return;
    if (outcome.kind === "previewed") {
      const warnings = warningsOfUpload(
        outcome.result.warnings,
        await savedWarningsFor(outcome.result.warnings, changedPositions),
        changedPositions,
      );
      if (run !== previewRun.current) return;
      const describeProblem = (problem: ModelPriceProblem) =>
        describeBatchProblem(problem, request.rows, fieldsOf(list));
      setPreview({
        request,
        result: outcome.result,
        uploaded: positions.length,
        warnings: [
          ...(upload.warnings ?? []),
          ...warnings
            .filter((warning) => !isInformational(warning))
            .map(describeProblem),
        ],
        notes: upload.notes ?? [],
        nameNotes: warnings.filter(isInformational).map(describeProblem),
      });
    } else if (outcome.kind === "invalid") {
      setServerErrors(
        outcome.errors.map((problem) =>
          describeBatchProblem(problem, request.rows, fieldsOf(list)),
        ),
      );
    } else {
      setSaveFailure(failureMessageOf(outcome));
    }
  };

  const save = async () => {
    if (!preview || !isSaveReady) return;
    setSaveFailure(undefined);
    const outcome = await send(preview.request, false);
    if (outcome.kind === "saved") {
      setOpen(false);
    } else if (outcome.kind === "invalid") {
      setServerErrors(
        outcome.errors.map((problem) =>
          describeBatchProblem(problem, preview.request.rows, fieldsOf(list)),
        ),
      );
      setPreview(undefined);
    } else {
      setSaveFailure(failureMessageOf(outcome));
      setPreview(undefined);
    }
  };

  const unchangedCount = preview
    ? Math.max(0, preview.uploaded - changeCount)
    : 0;
  // A name note says which spans a saved row will price. An upload that
  // changes nothing saves no row, so its notes would only repeat for every
  // prefixed model.
  const notes = preview
    ? [...preview.notes, ...(changeCount ? preview.nameNotes : [])]
    : [];
  const saveLabel = !preview
    ? "Save changes"
    : changeCount
      ? `Save ${changeCount} ${changeCount === 1 ? "change" : "changes"}`
      : "Nothing to save";
  const summary = described
    ? summarizeBatch({
        added: described.created.length,
        changed: described.updated.length,
        unchanged: unchangedCount,
      })
    : "";

  return (
    <Sheet
      open={open}
      onOpenChange={(next) => (next ? setOpen(true) : requestClose())}
    >
      <SheetContent
        side="right"
        className="flex w-full max-w-none flex-col p-0 sm:max-w-[720px]"
        header={<SheetTopBar variant="form" title="Batch update prices" />}
      >
        <div className="min-h-0 flex-1 space-y-4 overflow-y-auto px-6 pb-6">
          <SheetDescription className="comet-body-s text-muted-slate">
            Update many models at once. Models not in the update keep their
            current prices.
          </SheetDescription>
          <Tabs value={tab} onValueChange={setTab}>
            <TabsList variant="segmented-primary" className="w-fit">
              <TabsTrigger value="upload" variant="segmented-primary">
                Upload or paste JSON or CSV
              </TabsTrigger>
              <TabsTrigger value="skill" variant="segmented-primary">
                Use the Opik skill
              </TabsTrigger>
            </TabsList>
            <TabsContent value="upload" className="mt-4 space-y-3">
              <UploadField
                onFileSelect={onFile}
                accept=".json,application/json,.csv,text/csv"
                description="Drop a .json or .csv file or"
              />
              <p className="comet-body-xs text-muted-slate">
                The file is read once in your browser and not stored.
              </p>
              <div className="comet-body-xs flex items-center gap-3 text-muted-slate">
                <span className="h-px flex-1 bg-border" />
                or paste
                <span className="h-px flex-1 bg-border" />
              </div>
              <div className="max-h-80 overflow-y-auto rounded-md border">
                <CodeMirror
                  theme={theme}
                  value={text}
                  onChange={changeText}
                  minHeight="200px"
                  extensions={extensions}
                  placeholder={exampleOf(customRatesEnabled)}
                  basicSetup={EDITOR_BASIC_SETUP}
                />
              </div>
              {hasResults && (
                <div ref={resultsRef} className="space-y-3">
                  {parseErrors.length > 0 && (
                    <Alert variant="destructive" size="sm">
                      <AlertDescription size="sm">
                        <ul className="space-y-1">
                          {parseErrors.map((error, i) => (
                            <li key={i}>{error}</li>
                          ))}
                        </ul>
                      </AlertDescription>
                    </Alert>
                  )}
                  {saveFailure && (
                    <Alert variant="destructive" size="sm">
                      <AlertTitle size="sm">{SAVE_FAILURE_TITLE}</AlertTitle>
                      <AlertDescription size="sm">
                        {saveFailure}
                      </AlertDescription>
                    </Alert>
                  )}
                  {serverErrors.length > 0 && (
                    <Alert variant="destructive" size="sm">
                      <AlertDescription size="sm">
                        <ul className="space-y-1">
                          {serverErrors.map((error, i) => (
                            <li key={i}>{error}</li>
                          ))}
                        </ul>
                      </AlertDescription>
                    </Alert>
                  )}
                  {described && preview && (
                    <Alert
                      variant="callout"
                      size="sm"
                      data-testid="batch-preview"
                    >
                      <AlertTitle size="sm">{summary}</AlertTitle>
                      <AlertDescription size="sm">
                        <ul className="list-disc space-y-1 pl-5">
                          {described.created.map((line, i) => (
                            <li key={`c${i}`}>Added {line}</li>
                          ))}
                          {described.updated.map((line, i) => (
                            <li key={`u${i}`}>Changed {line}</li>
                          ))}
                          {described.fieldsCreated.map((line, i) => (
                            <li key={`f${i}`}>Added {line}</li>
                          ))}
                          {described.fieldsDeleted.map((line, i) => (
                            <li key={`d${i}`}>Removed {line}</li>
                          ))}
                          {notes.map((note, i) => (
                            <li key={`n${i}`}>{note}</li>
                          ))}
                        </ul>
                      </AlertDescription>
                    </Alert>
                  )}
                  {preview && preview.warnings.length > 0 && (
                    <SaveWarnings
                      data-testid="batch-preview-warnings"
                      warnings={preview.warnings}
                    />
                  )}
                </div>
              )}
              <ExpandableHint
                label="File format"
                contentTestId="batch-update-format"
              >
                <div className="space-y-4 [&_code]:rounded [&_code]:bg-background [&_code]:px-1 [&_code]:py-px [&_code]:font-code [&_code]:text-chart-burgundy">
                  <div className="space-y-1">
                    <p>
                      JSON: LiteLLM format, keyed by model name, prices per
                      token
                    </p>
                    <FormatKeys
                      keys={
                        customRatesEnabled
                          ? [...JSON_KEYS, ...JSON_RATE_KEYS]
                          : JSON_KEYS
                      }
                    />
                  </div>
                  <div className="space-y-1">
                    <p>CSV: one row per model, prices per 1M tokens</p>
                    <FormatKeys
                      keys={
                        customRatesEnabled
                          ? [
                              ...CSV_COLUMNS,
                              CUSTOM_RATES_KEY,
                              CUSTOM_RATE_UNITS_KEY,
                            ]
                          : CSV_COLUMNS
                      }
                    />
                  </div>
                  <ul className="list-disc space-y-1 pl-4">
                    <li>Files from Export (CSV or JSON) work as they are.</li>
                    <li>Leave the provider out for any provider.</li>
                    <li>
                      For an alias, set <code>priced_like</code>, e.g.{" "}
                      <code>gpt-4o on openai</code>.
                    </li>
                    <li>
                      In a CSV, an empty cell clears that value and a missing
                      column keeps it. Default rows are skipped.
                    </li>
                    {customRatesEnabled && (
                      <li>
                        Custom rates are keyed by usage key. In a LiteLLM file
                        they&apos;re per one unit, like its token prices:{" "}
                        <code>
                          &quot;custom_rates&quot;: {"{"}
                          &quot;web_search_requests&quot;: 0.01{"}"}
                        </code>{" "}
                        is $0.01 per request. In a CSV, a cell like{" "}
                        <code>
                          web_search_requests=10/1000; image_count=0.04
                        </code>{" "}
                        is in dollars per the number after the slash (
                        <code>rate_per</code> in Export&apos;s JSON), or per the
                        unit its field is quoted in. A key with no field yet
                        adds one, counted in the unit{" "}
                        <code>custom_rate_units</code> gives it, like{" "}
                        <code>clip_seconds=second</code>, or else in one read
                        from its name.
                      </li>
                    )}
                  </ul>
                </div>
              </ExpandableHint>
            </TabsContent>
            <TabsContent value="skill" className="mt-4 space-y-4">
              <p className="comet-body-xs text-muted-slate">
                Upload a price sheet in any format—Excel, PDF, or an email
                table—directly from Claude Code, Codex or Cursor. Review and
                confirm changes in your agent.
              </p>
              <div className="flex flex-col">
                <TimelineStep number={1}>
                  <div className="flex flex-col gap-2.5">
                    <h4 className="comet-body-s-accented">
                      Install the opik-price skill once
                    </h4>
                    <CodeSnippet
                      title="Terminal"
                      code={INSTALL_OPIK_PRICE_SKILL_COMMAND}
                    />
                    <p className="comet-body-xs text-muted-slate">
                      The skill needs an Opik API key of an organization admin.
                    </p>
                  </div>
                </TimelineStep>
                <TimelineStep number={2}>
                  <div className="flex flex-col gap-2.5">
                    <h4 className="comet-body-s-accented">
                      Ask Claude Code, Codex or Cursor
                    </h4>
                    <CodeSnippet title="Prompt" code={ASK} />
                  </div>
                </TimelineStep>
                <TimelineStep number={3} isLast>
                  <div className="flex flex-col gap-2.5">
                    <h4 className="comet-body-s-accented">The skill then</h4>
                    <ul className="comet-body-xs list-disc space-y-1 pl-5">
                      {SKILL_STEPS.map((step) => (
                        <li key={step}>{step}</li>
                      ))}
                    </ul>
                  </div>
                </TimelineStep>
              </div>
              <ExpandableHint label="Skill instructions">
                <p>
                  The skill uses the same organization price list as this page.
                  It reads the list and its version, sends your changes as a dry
                  run to show what would change, and saves with that version
                  only after you confirm. If someone saved in between, the save
                  is refused and the skill reads the list again.
                </p>
              </ExpandableHint>
            </TabsContent>
          </Tabs>
        </div>
        <div className="flex items-center justify-end gap-2 border-t px-6 py-3">
          <Button size="sm" variant="outline" onClick={requestClose}>
            Cancel
          </Button>
          {tab === "upload" && (
            <>
              <Button
                size="sm"
                variant={preview ? "outline" : "default"}
                onClick={previewChanges}
                disabled={isSaving || !hasText}
              >
                Preview changes
              </Button>
              <Button
                size="sm"
                onClick={save}
                disabled={isSaving || !changeCount || !isSaveReady}
              >
                {saveLabel}
              </Button>
            </>
          )}
        </div>
      </SheetContent>
      {discardDialog}
    </Sheet>
  );
};

export default BatchUpdateDrawer;
