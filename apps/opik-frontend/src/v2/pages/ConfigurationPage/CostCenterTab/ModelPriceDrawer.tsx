import React, { useEffect, useMemo, useRef, useState } from "react";
import uniqBy from "lodash/uniqBy";
import {
  Calendar,
  Copy,
  Info,
  Lock,
  Pencil,
  Pin,
  PinOff,
  Plus,
  RotateCcw,
  Trash,
  Trash2,
} from "lucide-react";
import { Sheet, SheetContent, SheetDescription, SheetTopBar } from "@/ui/sheet";
import { Button } from "@/ui/button";
import { Input } from "@/ui/input";
import { Label } from "@/ui/label";
import { Textarea } from "@/ui/textarea";
import { ToggleGroup, ToggleGroupItem } from "@/ui/toggle-group";
import { Alert, AlertDescription, AlertTitle } from "@/ui/alert";
import SelectBox from "@/shared/SelectBox/SelectBox";
import Autocomplete from "@/shared/Autocomplete/Autocomplete";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import useNavigationBlocker from "@/hooks/useNavigationBlocker";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import ExplainerIcon from "@/shared/ExplainerIcon/ExplainerIcon";
import { EXPLAINER_ID, EXPLAINERS_MAP } from "@/v2/constants/explainers";
import ResizableSidePanelArrowNavigation from "@/shared/ResizableSidePanel/ResizableSidePanelArrowNavigation";
import { cn } from "@/lib/utils";
import { formatDate } from "@/lib/date";
import {
  ANY_PROVIDER_LABEL,
  BuiltInPrice,
  MAX_RATES_PER_ROW,
  CatalogEntry,
  CatalogType,
  CopySource,
  CopySourceOf,
  ModelPriceReplaceResult,
  DrawerValues,
  LITELLM_KEYS,
  ModelPriceFieldDef,
  ModelPriceList,
  ModelPriceProblem,
  ModelPriceRate,
  ModelPriceRow,
  PRICE_FIELDS,
  PRICE_LABELS,
  PriceField,
  blockingWarnings,
  describeFarFromSavedRate,
  priceFromTypeOf,
  byFieldKey,
  canonicalFieldKey,
  canonicalPrice,
  canonicalRates,
  describePerToken,
  describeRatePer,
  describeRemoval,
  drawerValuesOf,
  emptyIfLabel,
  errorsForRow,
  fieldByKey,
  fieldsOf,
  findBuiltIn,
  findField,
  findKnownUsageKey,
  KNOWN_USAGE_KEYS,
  knownFieldOf,
  followInheritedCache,
  identityOf,
  isSetAsideRow,
  inheritedPrice,
  isInformational,
  isSameSavedRow,
  isSetAside,
  matchingNames,
  newFieldOf,
  overrideFields,
  priceKeyOf,
  problemsForRow,
  rateKeyNamedIn,
  rebasePrices,
  rebaseRates,
  rebaseValues,
  replaceOne,
  toEditableField,
  countRowsRating,
  fieldCategoryOf,
  withUnratedFieldsDropped,
  validateNewFieldKey,
  validateRates,
  soleProviderOf,
  describePricedBy,
  looksPerToken,
  validateRow,
} from "@/lib/model-prices";
import RatePriceLine, {
  KeyName,
  PRICE_ROW_GRID,
  READ_ONLY_INPUT,
  RateLine,
} from "./RatePriceLine";
import {
  PriceFieldGroup,
  PriceFieldOption,
  sureOptionOf,
} from "./PriceFieldCombobox";
import { FieldEdit } from "./FieldEditPopover";
import UsageHint from "./UsageHint";
import PriceFromTag from "@/shared/CostBreakdown/PriceFromTag";
import {
  DELETE_MODEL_LABEL,
  RESTORE_DEFAULTS_LABEL,
  providerIconOf,
  priceFromLabelOf,
  typeDescriptionOf,
} from "./format";
import useSaveModelPrices, {
  SAVE_FAILURE_TITLE,
  failureMessageOf,
} from "./useSaveModelPrices";
import { chargedPriceFieldsOf } from "./priceTerms";
import PriceInput, { KeptCheck } from "./PriceInput";
import SaveWarnings from "./SaveWarnings";
import WarningCallout from "@/shared/WarningCallout/WarningCallout";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";

export type DrawerTarget = {
  entry?: CatalogEntry;
};

type Line = {
  id: number;
  field: PriceField;
  value: string;
  locked: boolean;
  edited?: boolean;
};

const PROVIDER_EMPTY_MESSAGE =
  "Not in the list. Will be saved as a custom provider.";
const MODEL_EMPTY_MESSAGE = "Not in the list. Will be saved as a custom model.";
const ALIAS_TARGET_EMPTY_MESSAGE =
  "Not in the list. Saving checks that this model has a price.";
const SPANS_OWN_PROVIDER_LABEL = "Span's own provider";
const SET_PRICES_LABEL = "Set prices";
const COPY_FROM_MODEL_LABEL = "Copy from existing model";
const MAX_MODEL_SUGGESTIONS = 50;

const PROVIDER_LABEL_ID = "model-price-provider";
const MODEL_LABEL_ID = "model-price-model";
const ALIAS_PROVIDER_LABEL_ID = "model-price-alias-provider";
const ALIAS_MODEL_LABEL_ID = "model-price-alias-model";
const COPY_FROM_LABEL_ID = "model-price-copy-from";

const modelsMatching = (
  pricedModels: PricedModel[],
  typed: string,
  onProvider: string,
) =>
  matchingNames(
    Array.from(
      new Set(
        pricedModels
          .filter(
            (target) =>
              !onProvider.trim() ||
              target.provider.toLowerCase() === onProvider.trim().toLowerCase(),
          )
          .map((target) => target.model),
      ),
    ),
    typed,
  ).slice(0, MAX_MODEL_SUGGESTIONS);

const trackAddedPrice = (
  result: ModelPriceReplaceResult,
  builtIns: BuiltInPrice[],
) => {
  const added = result.created[0];
  if (!added) return;
  trackEvent(OpikEvent.MODEL_PRICE_ADDED, {
    kind: added.kind,
    type: findBuiltIn(builtIns, added.model, added.provider ?? "")
      ? "override"
      : "custom",
  });
};

type ModelPriceDrawerProps = {
  open: boolean;
  setOpen: (open: boolean) => void;
  target: DrawerTarget;
  list: ModelPriceList;
  builtIns: BuiltInPrice[];
  providers: string[];
  pricedModels: PricedModel[];
  copySourceOf: CopySourceOf;
  canEdit: boolean;
  isPinned?: boolean;
  onTogglePin?: () => void;
  navigation?: DrawerNavigation;
};

export type PricedModel = { model: string; provider: string };

export type DrawerNavigation = {
  hasPrevious: boolean;
  hasNext: boolean;
  onChange: (shift: 1 | -1) => void;
};

type ModelPriceFormProps = ModelPriceDrawerProps & {
  closeRef: React.MutableRefObject<() => void>;
};

const initialLines = (entry?: CatalogEntry): Line[] => {
  if (!entry) {
    return [
      { id: 1, field: "input_price", value: "", locked: false },
      { id: 2, field: "output_price", value: "", locked: false },
    ];
  }
  return PRICE_FIELDS.filter((field) => entry.prices[field]).map(
    (field, index) => ({
      id: index + 1,
      field,
      value: entry.prices[field] ?? "",
      locked: true,
    }),
  );
};

// Marked edited so followInheritedCache leaves them alone: a copied price is this model's own, not a built-in one to
// keep in step with its input price.
const copiedLinesOf = (
  prices: CopySource["prices"],
  newId: () => number,
): Line[] =>
  PRICE_FIELDS.filter((field) => prices[field]).map((field) => ({
    id: newId(),
    field,
    value: prices[field] ?? "",
    locked: true,
    edited: true,
  }));

type Copied = CopySource & { key: string };

const NOTHING_COPIED: Copied = { key: "", from: "", prices: {}, rates: [] };

const copyFingerprintOf = (copy: CopySource) =>
  JSON.stringify([
    PRICE_FIELDS.map((field) => canonicalPrice(copy.prices[field])),
    canonicalRates(copy.rates),
  ]);

const rebaseLines = (
  lines: Line[],
  prices: DrawerValues["prices"],
  newId: () => number,
): Line[] => {
  const kept = lines.flatMap((line) => {
    const value = prices[line.field];
    if (value !== undefined) return [{ ...line, value }];
    return line.locked ? [] : [{ ...line, value: "" }];
  });
  const shown = new Set(kept.map((line) => line.field));
  const added = PRICE_FIELDS.filter(
    (field) => prices[field] !== undefined && !shown.has(field),
  ).map((field) => ({
    id: newId(),
    field,
    value: prices[field] ?? "",
    locked: true,
  }));
  return [...kept, ...added];
};

type Loaded = { row?: ModelPriceRow; values: DrawerValues };

type ChangedElsewhere = { version: number; removed: boolean };

const typeOf = (
  loadedRow: ModelPriceRow | undefined,
  builtIn: BuiltInPrice | undefined,
): CatalogType => {
  if (loadedRow?.kind === "alias") return "alias";
  if (!builtIn) return "custom";
  return loadedRow && !isSetAside(loadedRow) ? "override" : "default";
};

const ratesOf = (row: ModelPriceRow | undefined): ModelPriceRate[] =>
  row?.kind === "alias" ? [] : (row?.custom_rates ?? []);

const rateLinesOf = (
  rates: ModelPriceRate[],
  nextId: () => number,
): RateLine[] =>
  rates.map((rate) => ({
    id: nextId(),
    fieldKey: rate.field_key,
    rate: rate.rate,
  }));

const RATE_PROBLEM_INDEX = /^custom_rates\[(\d+)\]/;
const FIELD_PROBLEM_INDEX = /^fields\[(\d+)\]/;

const DISCARD_MESSAGES = {
  prices: "The prices you changed here aren't saved yet.",
  note: "The note you changed here isn't saved yet.",
  pricesAndNote: "The prices and note you changed here aren't saved yet.",
  other: "Your changes here aren't saved yet.",
};

type Draft = {
  model: string;
  provider: string;
  kind: ModelPriceRow["kind"];
  aliasModel: string;
  aliasProvider: string;
  note: string;
  lines: Line[];
  rateLines: RateLine[];
  fieldEdits: Record<string, FieldEdit>;
};

// One comparable string, so an edit that is typed and then undone doesn't count as unsaved.
const draftKeyOf = (draft: Draft) =>
  JSON.stringify({
    model: draft.model.trim(),
    provider: draft.provider.trim(),
    kind: draft.kind,
    alias:
      draft.kind === "alias"
        ? [draft.aliasModel.trim(), draft.aliasProvider.trim()]
        : [],
    note: draft.note.trim(),
    prices: draft.lines
      .map((line) => `${line.field}=${canonicalPrice(line.value)}`)
      .filter((price) => !price.endsWith("="))
      .sort(),
    rates: draft.rateLines
      .filter((line) => line.rate.trim())
      .map(
        (line) =>
          `${canonicalFieldKey(line.fieldKey).toLowerCase()}=${canonicalPrice(line.rate)}`,
      )
      .sort(),
    fieldEdits: draft.fieldEdits,
  });

const NEW_FIELD_OPTION = "new";
const PRICE_OPTION = "price:";
const FIELD_OPTION = "field:";
const KNOWN_KEY_OPTION = "known:";

const ModelPriceForm: React.FC<ModelPriceFormProps> = ({
  setOpen,
  target,
  list,
  builtIns,
  providers,
  pricedModels,
  copySourceOf,
  canEdit,
  isPinned = false,
  onTogglePin,
  navigation,
  closeRef,
}) => {
  const { entry } = target;
  const isNew = !entry;
  // A toast would sit over this drawer's Save and Cancel buttons until it
  // closes, so a failed save is reported inside the drawer.
  const { send, isSaving } = useSaveModelPrices({ toastFailures: false });
  const nextId = useRef(10);

  const [model, setModel] = useState(entry?.model ?? "");
  const [provider, setProvider] = useState(entry?.provider ?? "");
  const [kind, setKind] = useState<ModelPriceRow["kind"]>(
    entry?.row?.kind ?? "fixed",
  );
  const [aliasModel, setAliasModel] = useState(
    entry?.row?.alias_of?.model ?? "",
  );
  const [aliasProvider, setAliasProvider] = useState(
    entry?.row?.alias_of?.provider ?? "",
  );
  const copySourceFor = (
    target: { model: string; provider: string },
    ownProvider: string,
  ): Copied => {
    const found =
      copySourceOf(target, ownProvider) ??
      (entry?.row?.kind === "alias" &&
      entry.aliasPrices &&
      identityOf(target) ===
        identityOf({
          model: entry.row.alias_of?.model ?? "",
          provider: entry.row.alias_of?.provider ?? "",
        })
        ? {
            from: `saved:${identityOf(target)}`,
            prices: entry.aliasPrices,
            rates: [],
          }
        : undefined);
    return found ? { ...found, key: found.from } : NOTHING_COPIED;
  };
  const [copied, setCopied] = useState<Copied>(() =>
    entry?.row?.kind === "alias"
      ? copySourceFor(
          {
            model: entry.row.alias_of?.model?.trim() ?? "",
            provider: entry.row.alias_of?.provider?.trim() ?? "",
          },
          entry.provider.trim(),
        )
      : NOTHING_COPIED,
  );
  const [lines, setLines] = useState<Line[]>(() =>
    copied.key
      ? copiedLinesOf(copied.prices, () => (nextId.current += 1))
      : initialLines(entry),
  );
  const [note, setNote] = useState(entry?.row?.note ?? "");
  const [rateLines, setRateLines] = useState<RateLine[]>(() =>
    rateLinesOf(
      copied.key ? copied.rates : ratesOf(entry?.row),
      () => (nextId.current += 1),
    ),
  );
  const [autoFocusId, setAutoFocusId] = useState<number>();
  const [focusRateId, setFocusRateId] = useState<number>();
  // A field typed here opens its editor once, so its unit is picked before a rate is typed in it.
  const [fieldEditorId, setFieldEditorId] = useState<number>();
  const openedFieldEditors = useRef(new Set<string>());
  const openFieldEditor = (id: number, key: string) => {
    const opened = `${id}:${key.toLowerCase()}`;
    if (openedFieldEditors.current.has(opened)) return;
    openedFieldEditors.current.add(opened);
    setFieldEditorId(id);
  };
  const customRatesEnabled = Boolean(list.custom_rates_enabled);
  const fields = useMemo(() => fieldsOf(list), [list]);
  const ownFieldCount = list.fields?.length ?? 0;
  const [fieldEdits, setFieldEdits] = useState<Record<string, FieldEdit>>({});
  const withEdit = (field: ModelPriceFieldDef): ModelPriceFieldDef => {
    const edit = fieldEdits[field.field_key.toLowerCase()];
    return edit && !field.built_in ? { ...field, ...edit } : field;
  };
  const editedOwnFields = (list.fields ?? []).map(withEdit);
  const hasOwnFieldEdit = (list.fields ?? []).some(
    (field) => fieldEdits[field.field_key.toLowerCase()],
  );
  const keyOfRate = (line: RateLine) =>
    findField(fields, line.fieldKey)?.field_key ??
    canonicalFieldKey(line.fieldKey);
  const usedFields = new Set(lines.map((line) => line.field));
  const freeFields = PRICE_FIELDS.filter((field) => !usedFields.has(field));
  const isRatedElsewhere = (line: RateLine, key: string) =>
    rateLines.some(
      (other) =>
        other.id !== line.id &&
        keyOfRate(other).toLowerCase() === key.toLowerCase(),
    );
  // The saved fields and prices a line's text matches, without the offer to add it as a new field.
  const optionGroupsOf = (line: RateLine): PriceFieldGroup[] => {
    const query = line.fieldKey.trim().toLowerCase();
    const matches = (...names: string[]) =>
      !query || names.some((name) => name.toLowerCase().includes(query));
    const canRateMore =
      rateLines.filter((other) => other.id !== line.id).length <
      MAX_RATES_PER_ROW;
    const fieldOption = (field: ModelPriceFieldDef): PriceFieldOption => ({
      value: `${FIELD_OPTION}${field.field_key}`,
      label: field.label,
      key: field.field_key,
      detail: `${field.field_key} · per ${describeRatePer(
        field.rate_per,
        field.unit,
      )}`,
    });
    const known = canRateMore
      ? KNOWN_USAGE_KEYS.flatMap((usageKey) => {
          const saved = findField(fields, usageKey.key);
          return !isRatedElsewhere(line, usageKey.key) &&
            matches(usageKey.label, usageKey.key, saved?.label ?? "")
            ? [{ usageKey, saved }]
            : [];
        })
      : [];
    const shownAsKnown = new Set(
      known.flatMap(({ saved }) =>
        saved ? [saved.field_key.toLowerCase()] : [],
      ),
    );
    const open = canRateMore
      ? fields.filter(
          (field) =>
            !isRatedElsewhere(line, field.field_key) &&
            !shownAsKnown.has(field.field_key.toLowerCase()) &&
            matches(field.label, field.field_key),
        )
      : [];
    return [
      {
        heading: "Token prices",
        options: freeFields
          .filter((field) => matches(PRICE_LABELS[field], LITELLM_KEYS[field]))
          .map((field) => ({
            value: `${PRICE_OPTION}${field}`,
            label: PRICE_LABELS[field],
            key: LITELLM_KEYS[field],
            detail: `${LITELLM_KEYS[field]} · per ${describeRatePer(1_000_000, "token")}`,
          })),
      },
      {
        heading: "Built-in fields",
        options: open.filter((field) => field.built_in).map(fieldOption),
      },
      {
        heading: "Provider keys",
        options: known.map(({ usageKey, saved }) =>
          saved
            ? { ...fieldOption(saved), label: usageKey.label }
            : {
                ...fieldOption(knownFieldOf(usageKey)),
                value: `${KNOWN_KEY_OPTION}${usageKey.key}`,
              },
        ),
      },
      {
        heading: "Your fields",
        options: open.filter((field) => !field.built_in).map(fieldOption),
      },
    ];
  };
  const optionsOf = (line: RateLine) =>
    optionGroupsOf(line).flatMap((group) => group.options);
  const resolveRate = (line: RateLine) => {
    const known = findField(fields, line.fieldKey);
    if (known) {
      return { key: known.field_key, field: withEdit(known), isNew: false };
    }
    const key = canonicalFieldKey(line.fieldKey);
    // Text that still matches a saved field or a price may be part of its name, so it becomes a new field only once
    // nothing matches it, or when "Add as a new field" is picked.
    if (
      !line.isTyped ||
      !key ||
      (!line.pickedAsNew && optionsOf(line).length > 0)
    ) {
      return { key, field: undefined, isNew: false };
    }
    const usageKey = findKnownUsageKey(key);
    const field = withEdit(usageKey ? knownFieldOf(usageKey) : newFieldOf(key));
    return {
      key,
      field: { ...field, category: fieldCategoryOf(key, field.unit) },
      isNew: true,
    };
  };
  // A rate left empty isn't saved, so a model that doesn't charge for a field simply has no rate for it.
  const sentRates = rateLines
    .filter((line) => line.rate.trim())
    .map((line) => ({ id: line.id, rate: line.rate, ...resolveRate(line) }));
  const newFields = uniqBy(
    sentRates.flatMap((sent) => (sent.isNew && sent.field ? [sent.field] : [])),
    (field) => field.field_key.toLowerCase(),
  );
  const newFieldIndexOf = (key: string) =>
    newFields.findIndex(
      (field) => field.field_key.toLowerCase() === key.toLowerCase(),
    );
  const ratedFields = sentRates.flatMap((sent) =>
    sent.field ? [sent.field] : [],
  );
  const [problems, setProblems] = useState<ModelPriceProblem[]>([]);
  const [sentFieldKeys, setSentFieldKeys] = useState<string[]>([]);
  const [warnings, setWarnings] = useState<ModelPriceProblem[]>([]);
  const [notes, setNotes] = useState<ModelPriceProblem[]>([]);
  const [saveFailure, setSaveFailure] = useState<string>();
  const [isDirty, setIsDirty] = useState(false);
  const [isRemoveOpen, setIsRemoveOpen] = useState(false);
  // The value each line's "Keep as is" accepted, held here so a save skips a check already answered and stops on
  // one that wasn't.
  const [kept, setKept] = useState<
    Record<number, Partial<Record<KeptCheck, string>>>
  >({});
  const [perTokenPrompt, setPerTokenPrompt] = useState<{
    lineId: number;
    at: number;
  }>();
  // Looked up in the latest catalog, not taken from the entry: the row can turn from an alias into a fixed price
  // while the drawer is open.
  const identityBuiltIn = useMemo(
    () =>
      entry ? findBuiltIn(builtIns, entry.model, entry.provider) : undefined,
    [builtIns, entry],
  );
  const [loaded, setLoaded] = useState<Loaded>(() => ({
    row: entry?.row,
    values: drawerValuesOf(entry?.row, identityBuiltIn),
  }));
  const [changedElsewhere, setChangedElsewhere] = useState<ChangedElsewhere>();

  const copyTarget = {
    model: aliasModel.trim(),
    provider: aliasProvider.trim(),
  };
  const source =
    kind === "alias" ? copySourceFor(copyTarget, provider.trim()) : copied;
  const rebasedRateLines = (
    base: ModelPriceRate[],
    theirs: ModelPriceRate[],
  ): RateLine[] =>
    rebaseRates(
      base,
      rateLines.map((line) => ({
        id: line.id,
        field_key: line.fieldKey,
        rate: line.rate,
        isTyped: line.isTyped,
        pickedAsNew: line.pickedAsNew,
      })),
      theirs,
      (rate) => ({
        ...rate,
        id: (nextId.current += 1),
        isTyped: false,
        pickedAsNew: false,
      }),
    ).map((rate) => ({
      id: rate.id,
      fieldKey: rate.field_key,
      rate: rate.rate,
      isTyped: rate.isTyped,
      pickedAsNew: rate.pickedAsNew,
    }));
  // A target that finds no row, as while its provider is retyped, keeps the copy and the prices typed over it, hidden
  // until the same row is found again.
  if (source.key && source.key !== copied.key) {
    setCopied(source);
    setLines(copiedLinesOf(source.prices, () => (nextId.current += 1)));
    setRateLines(rateLinesOf(source.rates, () => (nextId.current += 1)));
  } else if (
    source.key === copied.key &&
    copyFingerprintOf(source) !== copyFingerprintOf(copied)
  ) {
    // The model copied from got new prices while the drawer was open: a price still as copied takes the new one, and
    // an edited one stays.
    const shown = Object.fromEntries(
      lines.map((line) => [line.field, line.value]),
    );
    setCopied(source);
    setLines(
      rebaseLines(
        lines,
        rebasePrices(copied.prices, shown, source.prices),
        () => (nextId.current += 1),
      ).map((line) => ({ ...line, edited: true })),
    );
    setRateLines(rebasedRateLines(copied.rates, source.rates));
  }
  const rateKeyOf = (fieldKey: string) =>
    (
      findField(fields, fieldKey)?.field_key ?? canonicalFieldKey(fieldKey)
    ).toLowerCase();
  const ratesKeyOf = (rates: { fieldKey: string; rate: string }[]) =>
    rates
      .filter((rate) => rate.rate.trim())
      .map((rate) => `${rateKeyOf(rate.fieldKey)}=${canonicalPrice(rate.rate)}`)
      .sort()
      .join();
  const isCopyShown =
    kind === "alias" && Boolean(copied.key) && source.key === copied.key;
  const isCopyEdited =
    isCopyShown &&
    (PRICE_FIELDS.some(
      (field) =>
        canonicalPrice(lines.find((line) => line.field === field)?.value) !==
        canonicalPrice(copied.prices[field]),
    ) ||
      ratesKeyOf(rateLines) !==
        ratesKeyOf(
          copied.rates.map((rate) => ({
            fieldKey: rate.field_key,
            rate: rate.rate,
          })),
        ));
  // A copy left as it is stays tied to the model it came from, and follows its price changes; an edit to any of its
  // prices saves them as this model's own.
  const rowKind: ModelPriceRow["kind"] =
    kind === "alias" && !isCopyEdited ? "alias" : "fixed";
  const showsPrices = kind === "fixed" || isCopyShown;

  const builtIn = useMemo(
    () =>
      entry?.builtIn ??
      (rowKind === "fixed"
        ? entry
          ? identityBuiltIn
          : findBuiltIn(builtIns, model, provider)
        : undefined),
    [entry, identityBuiltIn, builtIns, model, provider, rowKind],
  );
  const type = entry
    ? typeOf(loaded.row, identityBuiltIn)
    : builtIn
      ? "override"
      : "custom";
  const pricedBy = loaded.row ? undefined : entry?.pricedBy;
  const isOrganizationOnly = type === "custom" || type === "alias";
  const keepsBuiltIn = Boolean(builtIn);
  const readOnly = !canEdit;

  const values = useMemo(() => {
    const result: Partial<Record<PriceField, string>> = {};
    lines.forEach((line) => {
      result[line.field] = line.value;
    });
    return result;
  }, [lines]);
  const savedPrices = keepsBuiltIn
    ? overrideFields(builtIn, values, loaded.row)
    : values;

  const draftKey = draftKeyOf({
    model,
    provider,
    kind,
    aliasModel,
    aliasProvider,
    note,
    lines,
    rateLines,
    fieldEdits,
  });
  // Unknown once someone else's save is merged in: then any edit counts as unsaved.
  const [loadedDraftKey, setLoadedDraftKey] = useState<string | undefined>(
    draftKey,
  );

  const identity = entry ? identityOf(entry.row ?? entry) : undefined;
  // A default has no row of its own. Only an override saved for it later is its row; an alias with the same name is
  // a separate entry and must not be pulled in here.
  const latestRow = identity
    ? list.rows.find(
        (row) =>
          identityOf(row) === identity &&
          (Boolean(entry?.row) || row.kind === "fixed"),
      )
    : undefined;
  // The list refetches in the background (window focus, after a 409), so someone else's save can land while
  // the drawer is open. Rebase in render, not in an effect, so the stale values are never shown or saved.
  if (identity && !isSameSavedRow(latestRow, loaded.row)) {
    const theirs = drawerValuesOf(latestRow, identityBuiltIn);
    const merged = rebaseValues(
      loaded.values,
      {
        kind: rowKind,
        aliasModel,
        aliasProvider,
        note,
        prices: rowKind === "alias" ? loaded.values.prices : values,
      },
      theirs,
    );
    setKind(merged.kind);
    if (merged.kind === "alias") setCopied(NOTHING_COPIED);
    setAliasModel(merged.aliasModel);
    setAliasProvider(merged.aliasProvider);
    setNote(merged.note);
    setLines((current) =>
      rebaseLines(current, merged.prices, () => (nextId.current += 1)),
    );
    setRateLines(rebasedRateLines(ratesOf(loaded.row), ratesOf(latestRow)));
    setLoaded({ row: latestRow, values: theirs });
    setLoadedDraftKey(undefined);
    setChangedElsewhere({ version: list.version, removed: !latestRow });
    setProblems([]);
    setWarnings([]);
    setNotes([]);
  }

  const buildRow = (): ModelPriceRow => {
    const base: ModelPriceRow = {
      model: model.trim(),
      provider: provider.trim(),
      kind: rowKind,
      note: note.trim() || undefined,
    };
    // Sent whole, even empty, which clears the saved rates. With custom rates off the backend refuses any, so
    // none are sent and it keeps what is saved.
    if (customRatesEnabled && rowKind === "fixed") {
      base.custom_rates = sentRates.map((sent) => ({
        field_key: sent.key,
        rate: sent.rate.trim(),
      }));
    }
    if (rowKind === "alias") {
      return {
        ...base,
        alias_of: { model: aliasModel.trim(), provider: aliasProvider.trim() },
      };
    }
    if (keepsBuiltIn) {
      return { ...base, ...overrideFields(builtIn, values, loaded.row) };
    }
    const prices: Partial<Record<PriceField, string>> = {};
    lines.forEach((line) => {
      const value = canonicalPrice(line.value);
      if (value) {
        prices[line.field] = value;
      }
    });
    return { ...base, ...prices };
  };

  const resetFeedback = () => {
    setProblems([]);
    setWarnings([]);
    setNotes([]);
    setSaveFailure(undefined);
    setIsDirty(true);
  };

  const hasUnsavedChanges = isDirty && canEdit && draftKey !== loadedDraftKey;
  // Names what changed, as EM does: the prices (rates among them), the note, both, or something else.
  const discardMessage = () => {
    const saved = loaded.row;
    const isOtherChange =
      (isNew && Boolean(model.trim() || provider.trim())) ||
      rowKind !== (saved?.kind ?? "fixed") ||
      (rowKind === "alias" &&
        (aliasModel.trim() !== (saved?.alias_of?.model ?? "") ||
          aliasProvider.trim() !== (saved?.alias_of?.provider ?? ""))) ||
      hasOwnFieldEdit;
    if (isOtherChange) return DISCARD_MESSAGES.other;
    const next = buildRow();
    const pricesChanged =
      PRICE_FIELDS.some(
        (field) =>
          canonicalPrice(next[field]) !== canonicalPrice(saved?.[field]),
      ) ||
      (next.custom_rates !== undefined &&
        JSON.stringify(canonicalRates(next.custom_rates)) !==
          JSON.stringify(canonicalRates(saved?.custom_rates ?? [])));
    const noteChanged = note.trim() !== (saved?.note ?? "").trim();
    if (pricesChanged && noteChanged) return DISCARD_MESSAGES.pricesAndNote;
    if (pricesChanged) return DISCARD_MESSAGES.prices;
    if (noteChanged) return DISCARD_MESSAGES.note;
    return DISCARD_MESSAGES.other;
  };
  const { DialogComponent: discardDialog, confirmLeave } = useNavigationBlocker(
    {
      condition: hasUnsavedChanges,
      title: "Discard your changes?",
      description: hasUnsavedChanges ? discardMessage() : undefined,
      confirmText: "Discard",
      cancelText: "Keep editing",
      onLeave: () => setOpen(false),
      blockBrowserHistory: true,
    },
  );
  const leave = (action: () => void) =>
    hasUnsavedChanges ? confirmLeave(action) : action();
  const requestClose = () => leave(() => setOpen(false));
  useEffect(() => {
    closeRef.current = requestClose;
  });

  const updateLine = (id: number, changes: Partial<Line>) => {
    resetFeedback();
    setLines((current) =>
      followInheritedCache(
        current.map((line) =>
          line.id === id ? { ...line, ...changes, edited: true } : line,
        ),
        builtIn,
        loaded.row,
      ),
    );
  };

  const editRates = (update: (current: RateLine[]) => RateLine[]) => {
    resetFeedback();
    setRateLines(update);
  };
  const addRate = () => {
    nextId.current += 1;
    const id = nextId.current;
    setAutoFocusId(id);
    editRates((current) => [
      ...current,
      { id, fieldKey: "", rate: "", isTyped: true },
    ]);
  };
  const changeRate = (id: number, changes: Partial<RateLine>) =>
    editRates((current) =>
      current.map((line) => (line.id === id ? { ...line, ...changes } : line)),
    );
  const removeRate = (id: number) =>
    editRates((current) => current.filter((line) => line.id !== id));
  const editField = (fieldKey: string, edit: FieldEdit) => {
    resetFeedback();
    setFieldEdits((current) => ({
      ...current,
      [fieldKey.toLowerCase()]: edit,
    }));
  };
  // This model counts once, by its draft, whether or not its saved row rates the field.
  const usedByOf = (fieldKey: string, line: RateLine) =>
    countRowsRating(
      list.rows.filter(
        (row) => !loaded.row || identityOf(row) !== identityOf(loaded.row),
      ),
      fieldKey,
    ) + (line.rate.trim() ? 1 : 0);

  const pickRate = (
    line: RateLine,
    option: PriceFieldOption,
    focusRate = true,
  ) => {
    if (option.value.startsWith(PRICE_OPTION)) {
      const field = option.value.slice(PRICE_OPTION.length) as PriceField;
      nextId.current += 1;
      const id = nextId.current;
      resetFeedback();
      setRateLines((current) =>
        current.filter((other) => other.id !== line.id),
      );
      setLines((current) =>
        followInheritedCache(
          [...current, { id, field, value: line.rate, locked: false }],
          builtIn,
          loaded.row,
        ),
      );
      return;
    }
    if (option.value === NEW_FIELD_OPTION) {
      const key = canonicalFieldKey(line.fieldKey);
      changeRate(line.id, { fieldKey: key, pickedAsNew: true });
      openFieldEditor(line.id, key);
      return;
    }
    if (option.value.startsWith(KNOWN_KEY_OPTION)) {
      if (focusRate) setFocusRateId(line.id);
      changeRate(line.id, {
        fieldKey: option.value.slice(KNOWN_KEY_OPTION.length),
        isTyped: true,
        pickedAsNew: true,
      });
      return;
    }
    if (focusRate) setFocusRateId(line.id);
    changeRate(
      line.id,
      option.value.startsWith(FIELD_OPTION)
        ? {
            fieldKey: option.value.slice(FIELD_OPTION.length),
            isTyped: false,
          }
        : { fieldKey: canonicalFieldKey(line.fieldKey) },
    );
  };
  // A key typed in full, or a name no other option shares, means that option, as if it were picked from the list.
  const commitRate = (line: RateLine) => {
    if (!line.isTyped || !line.fieldKey.trim()) return;
    const known = findField(fields, line.fieldKey);
    if (known) {
      if (!isRatedElsewhere(line, known.field_key)) {
        changeRate(line.id, { fieldKey: known.field_key, isTyped: false });
      }
      return;
    }
    const sure = sureOptionOf(optionsOf(line), line.fieldKey);
    if (sure) {
      pickRate(line, sure, false);
      return;
    }
    const { key, isNew } = resolveRate(line);
    if (isNew && !validateNewFieldKey(key, ownFieldCount)) {
      openFieldEditor(line.id, key);
    }
  };
  const rateGroupsOf = (line: RateLine): PriceFieldGroup[] => {
    const query = line.fieldKey.trim().toLowerCase();
    const others = rateLines.filter((other) => other.id !== line.id);
    const canRateMore = others.length < MAX_RATES_PER_ROW;
    const groups = optionGroupsOf(line);
    const key = canonicalFieldKey(line.fieldKey);
    const isTokenName = PRICE_FIELDS.some(
      (field) => PRICE_LABELS[field].toLowerCase() === query,
    );
    if (
      canRateMore &&
      key &&
      !isTokenName &&
      !findField(fields, key) &&
      !findKnownUsageKey(key) &&
      !isRatedElsewhere(line, key)
    ) {
      const field = newFieldOf(key);
      const otherNewKeys = new Set(
        others
          .map(resolveRate)
          .filter((other) => other.isNew)
          .map((other) => other.key.toLowerCase()),
      );
      const found = validateNewFieldKey(key, ownFieldCount + otherNewKeys.size);
      groups.push({
        heading: "New field",
        isMatch: false,
        options: [
          {
            value: NEW_FIELD_OPTION,
            label: `Add “${key}” as a new field`,
            detail:
              found?.message ??
              `${field.label} · per ${describeRatePer(
                field.rate_per,
                field.unit,
              )}`,
            disabled: Boolean(found),
          },
        ],
      });
    }
    return groups;
  };

  const addLine = () => {
    if (!freeFields.length) return;
    resetFeedback();
    nextId.current += 1;
    setLines((current) => [
      ...current,
      { id: nextId.current, field: freeFields[0], value: "", locked: false },
    ]);
  };

  const removeLine = (id: number) => {
    resetFeedback();
    setLines((current) =>
      followInheritedCache(
        current.filter((line) => line.id !== id),
        builtIn,
        loaded.row,
      ),
    );
  };

  const duplicate = !loaded.row
    ? list.rows.find(
        (row) => priceKeyOf(row) === priceKeyOf({ model, provider }),
      )
    : undefined;

  const rowToSaveOf = (remove: boolean) => {
    const next = remove ? undefined : buildRow();
    const isBuiltInPrice =
      next &&
      keepsBuiltIn &&
      rowKind === "fixed" &&
      PRICE_FIELDS.every((field) => !next[field]) &&
      !next.custom_rates?.length;
    // A saved override with every price back on the built-in one goes, note
    // and all, since a fixed row needs a price. A new model keeps its note, so
    // the save says a price is missing instead of closing on what was typed.
    return isBuiltInPrice && !(isNew && next.note) ? undefined : next;
  };
  // A default another row prices opens at the rates its spans pay, not the
  // built-in ones, so only an edit gives it something to save.
  const isKeptWarning = (warning: ModelPriceProblem) =>
    lines.some(
      (line) =>
        line.field === warning.field && kept[line.id]?.warning === line.value,
    );
  const isSetAside = isSetAsideRow(loaded.row, list.custom_rates_enabled);
  // A row sent without custom_rates keeps its saved ones, so a set-aside row can be saved once it has a token price;
  // without one it would go out with no price at all.
  const isSetAsideUnpriced =
    isSetAside &&
    PRICE_FIELDS.every((field) => !canonicalPrice(buildRow()[field]));
  const isUnchanged =
    !isNew &&
    (isSetAsideUnpriced ||
      (!hasOwnFieldEdit &&
        ((Boolean(pricedBy) && !isDirty) ||
          isSameSavedRow(rowToSaveOf(false), loaded.row))));

  // The backend and validateRates number rates in the order they're sent, a stable sort by usage key. A problem is
  // matched to the line at its place in that order, not by key, as new lines with no field picked share the key "".
  const sentLineIds = sentRates
    .map((sent) => ({ id: sent.id, field_key: sent.key }))
    .sort(byFieldKey)
    .map((sent) => sent.id);
  const newFieldProblems = () =>
    sentLineIds.flatMap((id, index) => {
      const sent = sentRates.find((rate) => rate.id === id);
      if (!sent?.isNew) return [];
      const found = validateNewFieldKey(
        sent.key,
        ownFieldCount + newFieldIndexOf(sent.key),
      );
      return found ? [{ ...found, field: `custom_rates[${index}]` }] : [];
    });

  const save = async (remove: boolean) => {
    setSaveFailure(undefined);
    const rowToSave = rowToSaveOf(remove);
    if (rowToSave) {
      const found = validateRow(rowToSave, builtIn);
      if (rowToSave.custom_rates) {
        // Checked in the order they're sent, so a problem names the same rate as one the backend reports.
        found.push(
          ...validateRates(
            canonicalRates(rowToSave.custom_rates),
            fieldByKey([...fields, ...newFields]),
            loaded.row?.custom_rates ?? [],
          ),
          ...newFieldProblems(),
        );
      }
      if (duplicate) {
        found.push({
          row: null,
          field: "model",
          code: "duplicate",
          message: `This model already has an organization price${
            identityOf(duplicate) === identityOf({ model, provider })
              ? ""
              : ` as ${duplicate.model}`
          }. Open it from the table to change it.`,
        });
      }
      if (found.length) {
        setProblems(found);
        return;
      }
      // With no built-in rate to compare with, the save's own check can't catch a price typed per token, and the
      // popover that does opens as the field loses focus: the moment a click on Save lands.
      const perTokenLine =
        rowKind === "fixed" &&
        lines.find(
          (line) =>
            looksPerToken(line.value) &&
            !canonicalPrice(builtIn?.[line.field]) &&
            kept[line.id]?.perToken !== line.value,
        );
      if (perTokenLine) {
        setPerTokenPrompt({ lineId: perTokenLine.id, at: Date.now() });
        return;
      }
    }
    if (!rowToSave && !loaded.row) {
      setOpen(false);
      return;
    }
    const single = replaceOne(list, loaded.row, rowToSave);
    const { index } = single;
    // A field typed or renamed here is saved in the same request as the rates on it; the request's fields are the
    // whole list.
    const request = withUnratedFieldsDropped(
      (rowToSave && newFields.length) || hasOwnFieldEdit
        ? {
            ...single.request,
            fields: [...editedOwnFields, ...newFields].map(toEditableField),
          }
        : single.request,
      list,
    );
    setSentFieldKeys(
      (request.fields ?? []).map((field) => field.field_key.toLowerCase()),
    );
    if (!warnings.length) {
      const preview = await send(request, true);
      if (preview.kind === "invalid") {
        setProblems(errorsForRow(preview.errors, index, request.rows));
        return;
      }
      if (preview.kind !== "previewed") {
        setSaveFailure(failureMessageOf(preview));
        return;
      }
      const rowWarnings =
        index >= 0 ? problemsForRow(preview.result.warnings, index) : [];
      const found = blockingWarnings(rowWarnings).filter(
        (warning) => !isKeptWarning(warning),
      );
      if (found.length) {
        setWarnings(found);
        setNotes(rowWarnings.filter(isInformational));
        return;
      }
    }
    const outcome = await send(request, false);
    if (outcome.kind === "saved") {
      trackAddedPrice(outcome.result, builtIns);
      setOpen(false);
    } else if (outcome.kind === "invalid") {
      setProblems(errorsForRow(outcome.errors, index, request.rows));
    } else {
      setWarnings([]);
      setSaveFailure(failureMessageOf(outcome));
    }
  };

  // The backend numbers a field's problems by its place in the request's fields, which leaves out fields no model
  // rates any more, so the place is read against the keys that were sent.
  const newFieldAt = (field?: string | null) => {
    const index = FIELD_PROBLEM_INDEX.exec(field ?? "")?.[1];
    const key = index === undefined ? undefined : sentFieldKeys[Number(index)];
    return newFields.find(
      (newField) => newField.field_key.toLowerCase() === key,
    );
  };
  const rateLineIdOf = (problem: ModelPriceProblem) => {
    const index = RATE_PROBLEM_INDEX.exec(problem.field ?? "")?.[1];
    if (index !== undefined) return sentLineIds[Number(index)];
    if (problem.field !== "custom_rates") return undefined;
    const keys = sentRates.map((sent) => sent.key);
    const key = rateKeyNamedIn(problem.message, keys, fields);
    return sentRates.find((sent) => key && sent.key === key)?.id;
  };
  const rateProblemsOf = (line: RateLine) => {
    const sent = sentRates.find((rate) => rate.id === line.id);
    return problems.filter((problem) => {
      if (rateLineIdOf(problem) === line.id) return true;
      const field = newFieldAt(problem.field);
      return Boolean(
        sent?.isNew &&
        field &&
        field.field_key.toLowerCase() === sent.key.toLowerCase(),
      );
    });
  };
  const fieldProblems = (field: string) =>
    problems.filter((problem) => problem.field === field);
  const fieldWarnings = (field: string) =>
    warnings.filter((warning) => warning.field === field);
  const firstWarnedLine = lines.find(
    (line) =>
      fieldWarnings(line.field).length > 0 &&
      kept[line.id]?.warning !== line.value,
  );
  const providerProblems = fieldProblems("provider");
  const isPriceShownByItsField = (field?: string | null) =>
    showsPrices && usedFields.has(field as PriceField);
  const isShownByItsField = (field?: string | null) => {
    if (!field) return false;
    if (field === "note") return true;
    if (field === "model" || field === "provider") return isNew;
    if (field.startsWith("alias_of")) return kind === "alias";
    if (field === "custom_rates" || field.startsWith("custom_rates[")) {
      return customRatesEnabled && showsPrices;
    }
    if (field.startsWith("fields[")) {
      return customRatesEnabled && showsPrices && Boolean(newFieldAt(field));
    }
    return isPriceShownByItsField(field);
  };
  const isRateWarning = (warning: ModelPriceProblem) =>
    customRatesEnabled &&
    showsPrices &&
    Boolean(
      warning.field === "custom_rates" ||
      warning.field?.startsWith("custom_rates["),
    );
  const rateWarningsOf = (line: RateLine) =>
    warnings.filter(
      (warning) => isRateWarning(warning) && rateLineIdOf(warning) === line.id,
    );
  const ratesWarnings = warnings.filter(
    (warning) => isRateWarning(warning) && rateLineIdOf(warning) === undefined,
  );
  const listedWarnings = warnings.filter(
    (warning) =>
      !isPriceShownByItsField(warning.field) && !isRateWarning(warning),
  );
  const priceProblems = problems.filter(
    (problem) => problem.code === "no_price",
  );
  const generalProblems = problems.filter(
    (problem) =>
      problem.code !== "no_price" && !isShownByItsField(problem.field),
  );

  const title = entry ? entry.model : "New model";
  const pinLabel = isPinned ? "Unpin" : "Pin to the top";
  const hasRates = customRatesEnabled && showsPrices;
  const linePrices = Object.fromEntries(
    lines.map((line) => [line.field, line.value]),
  );
  const chargedPrices = chargedPriceFieldsOf(linePrices, builtIn, loaded.row);
  const showsAddPrice = canEdit && (freeFields.length > 0 || hasRates);
  const isAtRateLimit =
    hasRates && !freeFields.length && rateLines.length >= MAX_RATES_PER_ROW;
  const lastUpdated =
    loaded.row?.last_updated_at ??
    loaded.row?.created_at ??
    entry?.lastUpdatedAt;
  const lastUpdatedAt = lastUpdated ? formatDate(lastUpdated) : undefined;
  const helpText = keepsBuiltIn
    ? "Per-token prices are shown per 1M tokens for readability. Empty = built-in price."
    : "Per-token prices are shown per 1M tokens for readability. Empty = no price (not $0).";
  const providerLabel = provider.trim() || ANY_PROVIDER_LABEL;
  const ProviderIcon = providerIconOf(provider.trim());
  const modelSuggestions = useMemo(
    () =>
      isNew && kind === "fixed"
        ? modelsMatching(pricedModels, model, provider)
        : [],
    [isNew, kind, pricedModels, model, provider],
  );
  const aliasModelSuggestions = useMemo(
    () =>
      kind === "alias" && !readOnly
        ? modelsMatching(pricedModels, aliasModel, aliasProvider)
        : [],
    [kind, readOnly, pricedModels, aliasModel, aliasProvider],
  );

  return (
    <>
      <SheetTopBar
        variant="form"
        title={title}
        titleSuffix={
          onTogglePin && (
            <TooltipWrapper hoverOnly content={pinLabel}>
              <Button
                variant="ghost"
                size="icon-2xs"
                className="group/pin"
                aria-label={pinLabel}
                aria-pressed={isPinned}
                onClick={onTogglePin}
              >
                {isPinned ? (
                  <>
                    <Pin className="group-hover/pin:hidden" />
                    <PinOff className="hidden group-hover/pin:block" />
                  </>
                ) : (
                  <Pin />
                )}
              </Button>
            </TooltipWrapper>
          )
        }
      >
        {!isNew && (
          <PriceFromTag
            type={priceFromTypeOf({
              type,
              pricedBy,
              pricedByType: entry?.pricedByType,
            })}
            label={priceFromLabelOf({ type, pricedBy })}
            tooltip={typeDescriptionOf({
              type,
              pricedBy,
              builtIn,
              row: loaded.row,
            })}
            size="default"
          />
        )}
        {navigation && (
          <ResizableSidePanelArrowNavigation
            showSeparator={false}
            horizontalNavigation={{
              ...navigation,
              onChange: (shift) => leave(() => navigation.onChange(shift)),
            }}
          />
        )}
      </SheetTopBar>
      <SheetDescription className="sr-only">
        <span>{`Price from ${priceFromLabelOf({ type, pricedBy })}`}</span>,{" "}
        <span>{providerLabel}</span>
      </SheetDescription>
      <div className="min-h-0 flex-1 space-y-5 overflow-y-auto px-6 pb-6">
        {!isNew && (
          <div className="comet-body-s flex flex-wrap items-center justify-between gap-3 text-foreground">
            <div className="flex items-center gap-1 text-muted-slate">
              Provider:
              {ProviderIcon && <ProviderIcon className="size-3.5 shrink-0" />}
              <span className="text-foreground">{providerLabel}</span>
            </div>
            {lastUpdatedAt && (
              <TooltipWrapper content={`Last updated: ${lastUpdatedAt}`}>
                <div className="flex items-center gap-1">
                  <Calendar className="size-3.5 shrink-0 text-muted-slate" />{" "}
                  {lastUpdatedAt}
                </div>
              </TooltipWrapper>
            )}
          </div>
        )}
        {pricedBy && (
          <p
            className="comet-body-s text-muted-slate"
            data-testid="model-price-priced-by"
          >
            <span>{describePricedBy(pricedBy)}</span>. A price saved here is for{" "}
            <span>{providerLabel}</span> only, and a rate left empty uses the
            built-in price.
          </p>
        )}
        {changedElsewhere && (
          <WarningCallout
            role="status"
            data-testid="model-price-changed-elsewhere"
          >
            <p>
              {changedElsewhere.removed
                ? `Someone else removed this model's organization price (version ${changedElsewhere.version}). Saving adds it back with the values below.`
                : `Someone else saved version ${changedElsewhere.version} while you were editing. Their prices are loaded below and your changes are kept on top. Review them before saving.`}
            </p>
          </WarningCallout>
        )}
        {isNew && (
          <div className="grid grid-cols-2 gap-3">
            <div className="space-y-1.5">
              <Label id={PROVIDER_LABEL_ID}>Provider</Label>
              <Autocomplete
                aria-labelledby={PROVIDER_LABEL_ID}
                dimension="sm"
                placeholder={ANY_PROVIDER_LABEL}
                value={provider}
                items={matchingNames(providers, provider)}
                emptyMessage={PROVIDER_EMPTY_MESSAGE}
                hasError={providerProblems.length > 0}
                onValueChange={(value) => {
                  resetFeedback();
                  setProvider(emptyIfLabel(value, ANY_PROVIDER_LABEL));
                }}
              />
              {providerProblems.map((problem, i) => (
                <p key={i} className="comet-body-xs text-destructive">
                  {problem.message}
                </p>
              ))}
            </div>
            <div className="space-y-1.5">
              <Label id={MODEL_LABEL_ID}>Model name</Label>
              {kind === "alias" ? (
                <Input
                  aria-labelledby={MODEL_LABEL_ID}
                  dimension="sm"
                  className={cn(
                    fieldProblems("model").length > 0 && "border-destructive",
                  )}
                  placeholder="e.g. acme-finetune-v3"
                  value={model}
                  onChange={(event) => {
                    resetFeedback();
                    setModel(event.target.value);
                  }}
                />
              ) : (
                <Autocomplete
                  aria-labelledby={MODEL_LABEL_ID}
                  dimension="sm"
                  placeholder="e.g. acme-finetune-v3"
                  value={model}
                  items={modelSuggestions}
                  emptyMessage={MODEL_EMPTY_MESSAGE}
                  hasError={fieldProblems("model").length > 0}
                  onValueChange={(value) => {
                    resetFeedback();
                    setModel(value);
                  }}
                  onPick={(picked) => {
                    const builtInProvider = provider.trim()
                      ? undefined
                      : soleProviderOf(builtIns, picked);
                    if (builtInProvider) setProvider(builtInProvider);
                  }}
                />
              )}
              {fieldProblems("model").map((problem, i) => (
                <p key={i} className="comet-body-xs text-destructive">
                  {problem.message}
                </p>
              ))}
            </div>
          </div>
        )}

        {canEdit && isNew && (
          <ToggleGroup
            type="single"
            value={kind}
            onValueChange={(value) => {
              if (!value) return;
              resetFeedback();
              if (value === "alias") {
                setCopied(NOTHING_COPIED);
              } else if (!lines.length) {
                setLines(initialLines());
              }
              setKind(value as ModelPriceRow["kind"]);
            }}
            variant="secondary"
            className="!-mb-2 !mt-3 w-fit"
          >
            <ToggleGroupItem value="fixed" size="xs" className="gap-1">
              <Pencil className="size-3.5" />
              {SET_PRICES_LABEL}
            </ToggleGroupItem>
            <ToggleGroupItem value="alias" size="xs" className="gap-1">
              <Copy className="size-3.5" />
              {COPY_FROM_MODEL_LABEL}
              <ExplainerIcon
                {...EXPLAINERS_MAP[EXPLAINER_ID.what_is_a_model_alias]}
              />
            </ToggleGroupItem>
          </ToggleGroup>
        )}

        {kind === "alias" && (
          <div className="space-y-1.5">
            <h4 id={COPY_FROM_LABEL_ID} className="comet-body-s-accented">
              Copy from
            </h4>
            <div className="grid grid-cols-2 gap-3">
              <div className="space-y-1.5">
                <Label id={ALIAS_PROVIDER_LABEL_ID}>Provider</Label>
                {readOnly ? (
                  <Input
                    aria-labelledby={`${COPY_FROM_LABEL_ID} ${ALIAS_PROVIDER_LABEL_ID}`}
                    dimension="sm"
                    className={READ_ONLY_INPUT}
                    placeholder={SPANS_OWN_PROVIDER_LABEL}
                    value={aliasProvider}
                    readOnly
                  />
                ) : (
                  <Autocomplete
                    aria-labelledby={`${COPY_FROM_LABEL_ID} ${ALIAS_PROVIDER_LABEL_ID}`}
                    dimension="sm"
                    placeholder={SPANS_OWN_PROVIDER_LABEL}
                    value={aliasProvider}
                    items={matchingNames(providers, aliasProvider)}
                    emptyMessage={PROVIDER_EMPTY_MESSAGE}
                    onValueChange={(value) => {
                      resetFeedback();
                      setAliasProvider(
                        emptyIfLabel(value, SPANS_OWN_PROVIDER_LABEL),
                      );
                    }}
                    // Typing keeps the model, so fixing a letter of the provider, or typing it after the model, loses
                    // nothing. Only a picked provider that doesn't price the model clears it.
                    onPick={(picked) => {
                      const target = {
                        model: aliasModel.trim(),
                        provider: emptyIfLabel(
                          picked,
                          SPANS_OWN_PROVIDER_LABEL,
                        ).trim(),
                      };
                      if (
                        target.model &&
                        !copySourceFor(target, provider.trim()).key
                      ) {
                        setAliasModel("");
                        setCopied(NOTHING_COPIED);
                      }
                    }}
                  />
                )}
              </div>
              <div className="space-y-1.5">
                <Label id={ALIAS_MODEL_LABEL_ID}>Model</Label>
                {readOnly ? (
                  <Input
                    aria-labelledby={`${COPY_FROM_LABEL_ID} ${ALIAS_MODEL_LABEL_ID}`}
                    dimension="sm"
                    className={READ_ONLY_INPUT}
                    placeholder="e.g. gpt-4o"
                    value={aliasModel}
                    readOnly
                  />
                ) : (
                  <Autocomplete
                    aria-labelledby={`${COPY_FROM_LABEL_ID} ${ALIAS_MODEL_LABEL_ID}`}
                    dimension="sm"
                    placeholder="e.g. gpt-4o"
                    value={aliasModel}
                    items={aliasModelSuggestions}
                    emptyMessage={ALIAS_TARGET_EMPTY_MESSAGE}
                    onValueChange={(value) => {
                      resetFeedback();
                      setAliasModel(value);
                    }}
                  />
                )}
              </div>
              {problems
                .filter((problem) => problem.field?.startsWith("alias_of"))
                .map((problem, i) => (
                  <p
                    key={i}
                    className="comet-body-xs col-span-2 text-destructive"
                  >
                    {problem.message}
                  </p>
                ))}
            </div>
          </div>
        )}
        {showsPrices && (
          <div className="space-y-3">
            <div>
              <h4 className="comet-body-s-accented">Prices</h4>
              <p className="comet-body-xs text-muted-slate">{helpText}</p>
            </div>
            {lines.map((line) => {
              const builtInValue = builtIn?.[line.field];
              const inherited = inheritedPrice(
                builtIn,
                savedPrices,
                line.field,
              );
              const canReset =
                !isOrganizationOnly &&
                canEdit &&
                builtInValue &&
                canonicalPrice(line.value) !== builtInValue;
              const lineProblems = fieldProblems(line.field);
              const lineWarnings = fieldWarnings(line.field);
              // From what the save keeps: a box still showing the built-in price is left
              // out of it.
              const perToken = describePerToken(
                savedPrices[line.field],
                keepsBuiltIn ? inherited : undefined,
                inherited === builtInValue ? undefined : "input is free",
              );
              return (
                <div
                  key={line.id}
                  className="space-y-1"
                  data-testid="model-price-line"
                >
                  <div className={cn(PRICE_ROW_GRID, "items-center")}>
                    {line.locked || readOnly ? (
                      <div className="comet-body-s flex h-8 items-center gap-2 rounded-md bg-muted px-3">
                        {line.locked && (
                          <Lock className="size-3.5 text-light-slate" />
                        )}
                        {PRICE_LABELS[line.field]}
                      </div>
                    ) : (
                      <SelectBox
                        className="h-8"
                        value={line.field}
                        onChange={(field: PriceField) =>
                          updateLine(line.id, { field })
                        }
                        options={PRICE_FIELDS.filter(
                          (field) =>
                            field === line.field || !usedFields.has(field),
                        ).map((field) => ({
                          value: field,
                          label: PRICE_LABELS[field],
                        }))}
                      />
                    )}
                    <PriceInput
                      label={PRICE_LABELS[line.field]}
                      className={readOnly ? READ_ONLY_INPUT : undefined}
                      placeholder={inherited ?? "No price"}
                      value={line.value}
                      readOnly={readOnly}
                      hasError={lineProblems.length > 0}
                      warnings={lineWarnings.map(({ message }) => message)}
                      opensOnWarnings={line.id === firstWarnedLine?.id}
                      promptedAt={
                        perTokenPrompt?.lineId === line.id
                          ? perTokenPrompt.at
                          : undefined
                      }
                      keptPerToken={kept[line.id]?.perToken}
                      keptWarning={kept[line.id]?.warning}
                      builtInPrice={builtInValue}
                      onValueChange={(value) => updateLine(line.id, { value })}
                      onKeep={(check) =>
                        setKept((current) => ({
                          ...current,
                          [line.id]: {
                            ...current[line.id],
                            [check]: line.value,
                          },
                        }))
                      }
                      onUseBuiltIn={
                        canReset
                          ? () =>
                              updateLine(line.id, { value: builtInValue ?? "" })
                          : undefined
                      }
                    />
                    {canReset ? (
                      <TooltipWrapper content="Reset to built-in price">
                        <Button
                          variant="ghost"
                          size="icon-sm"
                          aria-label={`Reset ${
                            PRICE_LABELS[line.field]
                          } to the built-in price`}
                          onClick={() =>
                            updateLine(line.id, {
                              value: builtInValue ?? "",
                            })
                          }
                        >
                          <RotateCcw className="size-3.5" />
                        </Button>
                      </TooltipWrapper>
                    ) : !line.locked && canEdit ? (
                      <Button
                        variant="ghost"
                        size="icon-sm"
                        aria-label={`Remove ${PRICE_LABELS[line.field]}`}
                        onClick={() => removeLine(line.id)}
                      >
                        <Trash2 className="size-3.5" />
                      </Button>
                    ) : (
                      <span className="w-8" />
                    )}
                  </div>
                  <div
                    className={cn(
                      PRICE_ROW_GRID,
                      "comet-body-xs text-light-slate",
                    )}
                  >
                    <span className="break-words">
                      <KeyName name={LITELLM_KEYS[line.field]} />
                    </span>
                    {lineProblems.length > 0 ? (
                      <div className="col-span-2 space-y-1 break-words">
                        {lineProblems.map((problem, i) => (
                          <p key={i} className="text-destructive">
                            {problem.message}
                          </p>
                        ))}
                      </div>
                    ) : (
                      <TooltipWrapper content={perToken}>
                        <span className="truncate">{perToken}</span>
                      </TooltipWrapper>
                    )}
                  </div>
                </div>
              );
            })}
            {priceProblems.map((problem, i) => (
              <p key={i} className="comet-body-xs text-destructive">
                {problem.message}
              </p>
            ))}
            {hasRates &&
              rateLines.map((line) => {
                const { field, isNew: isNewField } = resolveRate(line);
                return (
                  <RatePriceLine
                    key={line.id}
                    line={line}
                    field={field}
                    isNewField={isNewField}
                    groups={line.isTyped ? rateGroupsOf(line) : []}
                    readOnly={readOnly}
                    problems={rateProblemsOf(line)}
                    warnings={rateWarningsOf(line).map((warning) =>
                      describeFarFromSavedRate(warning, fields),
                    )}
                    autoFocus={line.id === autoFocusId}
                    focusRate={line.id === focusRateId}
                    onKeyChange={(fieldKey) =>
                      changeRate(line.id, { fieldKey, pickedAsNew: false })
                    }
                    onPick={(option) => pickRate(line, option)}
                    onCommit={() => commitRate(line)}
                    onRateChange={(rate) => changeRate(line.id, { rate })}
                    onRemove={() => removeRate(line.id)}
                    fieldEditor={
                      !readOnly && field && !field.built_in
                        ? {
                            usedBy: usedByOf(field.field_key, line),
                            onDone: (edit) => editField(field.field_key, edit),
                            autoOpen: line.id === fieldEditorId,
                            onAutoOpened: () => setFieldEditorId(undefined),
                          }
                        : undefined
                    }
                  />
                );
              })}
            {hasRates &&
              problems
                .filter(
                  (problem) =>
                    problem.field === "custom_rates" &&
                    rateLineIdOf(problem) === undefined,
                )
                .map((problem, i) => (
                  <p key={i} className="comet-body-xs text-destructive">
                    {problem.message}
                  </p>
                ))}
            {ratesWarnings.map((warning, i) => (
              <p
                key={i}
                className="comet-body-xs text-warning-box-text"
                data-testid="custom-rate-warning"
              >
                {describeFarFromSavedRate(warning, fields)}
              </p>
            ))}
            {showsAddPrice && (
              <TooltipWrapper
                content={
                  isAtRateLimit
                    ? `At most ${MAX_RATES_PER_ROW} custom rates`
                    : undefined
                }
              >
                <span className="inline-flex">
                  <Button
                    variant="outline"
                    size="sm"
                    disabled={isAtRateLimit}
                    onClick={hasRates ? addRate : addLine}
                  >
                    <Plus className="mr-1.5 size-3.5" />
                    Add price
                  </Button>
                </span>
              </TooltipWrapper>
            )}
          </div>
        )}

        {readOnly ? (
          note && (
            <div className="space-y-1.5">
              <h4 className="comet-body-s-accented">Note</h4>
              <p className="comet-body-s whitespace-pre-wrap break-words">
                {note}
              </p>
            </div>
          )
        ) : (
          <div className="space-y-1.5">
            <Label htmlFor="model-price-note">Note</Label>
            <Textarea
              id="model-price-note"
              rows={3}
              className="min-h-[76px]"
              placeholder="Why was this changed? e.g. negotiated rate, contract #…"
              value={note}
              onChange={(event) => {
                resetFeedback();
                setNote(event.target.value);
              }}
            />
            {fieldProblems("note").map((problem, i) => (
              <p key={i} className="comet-body-xs text-destructive">
                {problem.message}
              </p>
            ))}
          </div>
        )}

        {hasRates && (
          <UsageHint
            fields={ratedFields}
            provider={provider}
            model={model}
            hasTokenPrices={
              chargedPrices.has("input_price") ||
              chargedPrices.has("output_price")
            }
            hasCacheRead={chargedPrices.has("cache_read_price")}
            hasCacheWrite={chargedPrices.has("cache_write_price")}
          />
        )}

        {saveFailure && (
          <Alert variant="destructive" size="sm">
            <AlertTitle size="sm">{SAVE_FAILURE_TITLE}</AlertTitle>
            <AlertDescription size="sm">{saveFailure}</AlertDescription>
          </Alert>
        )}
        {generalProblems.length > 0 && (
          <Alert variant="destructive" size="sm">
            <AlertDescription size="sm">
              <ul className="space-y-1">
                {generalProblems.map((problem, i) => (
                  <li key={i}>{problem.message}</li>
                ))}
              </ul>
            </AlertDescription>
          </Alert>
        )}

        {listedWarnings.length > 0 && (
          <SaveWarnings
            data-testid="model-price-warnings"
            warnings={listedWarnings.map((warning) => warning.message)}
          />
        )}
        {notes.length > 0 && (
          <Alert variant="callout" size="sm" data-testid="model-price-notes">
            <Info />
            <AlertDescription size="sm">
              {notes.map((savedNote, i) => (
                <p key={i}>{savedNote.message}</p>
              ))}
            </AlertDescription>
          </Alert>
        )}
        {canEdit && isSetAside && (
          <Alert variant="callout" size="sm">
            <Info />
            <AlertDescription size="sm">
              {isSetAsideUnpriced
                ? "Custom rates are off for your organization, and they're this model's only saved prices. Add a token price to save it. Its custom rates stay as they are."
                : "Custom rates are off for your organization. Saving keeps this model's custom rates, and they bill again once custom rates are back on."}
            </AlertDescription>
          </Alert>
        )}
      </div>

      <div className="flex items-center gap-2 border-t px-6 py-3">
        {canEdit ? (
          <>
            {type === "override" && loaded.row && (
              <Button
                size="sm"
                variant="outline"
                disabled={isSaving || isSetAside}
                onClick={() => save(true)}
              >
                <RotateCcw className="mr-1.5 size-3.5" />
                {RESTORE_DEFAULTS_LABEL}
              </Button>
            )}
            {isOrganizationOnly && loaded.row && (
              <Button
                size="sm"
                variant="outline"
                disabled={isSaving || isSetAside}
                onClick={() => setIsRemoveOpen(true)}
              >
                <Trash className="mr-1.5 size-3.5" />
                {DELETE_MODEL_LABEL}
              </Button>
            )}
            <div className="ml-auto flex items-center gap-2">
              <Button size="sm" variant="outline" onClick={requestClose}>
                Cancel
              </Button>
              <Button
                size="sm"
                onClick={() => save(false)}
                disabled={isSaving || isUnchanged}
              >
                {warnings.length
                  ? "Save anyway"
                  : isNew
                    ? "Add model"
                    : "Save changes"}
              </Button>
            </div>
          </>
        ) : (
          <p className="comet-body-xs text-muted-slate">
            Only organization admins can change prices.
          </p>
        )}
      </div>
      {discardDialog}
      <ConfirmDialog
        open={isRemoveOpen}
        setOpen={setIsRemoveOpen}
        onConfirm={() => save(true)}
        title={`Delete ${title}`}
        description={describeRemoval(
          Boolean(identityBuiltIn),
          Boolean(loaded.row?.custom_rates?.length),
        )}
        confirmText={DELETE_MODEL_LABEL}
        confirmButtonVariant="destructive"
      />
    </>
  );
};

const ModelPriceDrawer: React.FC<ModelPriceDrawerProps> = (props) => {
  const { open, setOpen, target } = props;
  const closeRef = useRef<() => void>(() => setOpen(false));

  // Only the form is keyed by model, so stepping through models with
  // Previous / Next keeps the sheet open instead of replaying its slide-in.
  return (
    <Sheet
      open={open}
      onOpenChange={(next) => (next ? setOpen(true) : closeRef.current())}
    >
      <SheetContent
        side="right"
        className="flex w-full max-w-none flex-col p-0 sm:max-w-[560px]"
        header={null}
      >
        <ModelPriceForm
          key={target.entry?.key ?? "new"}
          {...props}
          closeRef={closeRef}
        />
      </SheetContent>
    </Sheet>
  );
};

export default ModelPriceDrawer;
