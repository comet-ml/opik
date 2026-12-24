import React, { useMemo, useState } from "react";
import { ChevronDown } from "lucide-react";
import useLocalStorageState from "use-local-storage-state";
import { cn } from "@/lib/utils";
import { countNullValues, omitNullValues } from "@/lib/nullValues";
import {
  useSyntaxHighlighterMode,
  useSyntaxHighlighterCode,
  useSyntaxHighlighterOptions,
} from "@/shared/SyntaxHighlighter/hooks/useSyntaxHighlighterHooks";
import {
  MODE_TYPE,
  UNUSED_SYNTAX_HIGHLIGHTER_KEY,
} from "@/shared/SyntaxHighlighter/constants";
import { generateSyntaxHighlighterCode } from "@/shared/SyntaxHighlighter/utils";
import { PrettifyConfig } from "@/shared/SyntaxHighlighter/types";
import { QuickFilterCodeConfig } from "@/shared/SyntaxHighlighter/quickFilterExtension";
import {
  QuickFilterSection,
  useQuickAttributeFilter,
} from "@/shared/filter-chips/QuickAttributeFilterContext";
import CodeBlockModeSelect from "./CodeBlockModeSelect";
import CodeBlockSearch from "./CodeBlockSearch";
import CodeBlockCopy from "./CodeBlockCopy";
import CodeBlockHideNulls from "./CodeBlockHideNulls";
import CodeBlockBody from "./CodeBlockBody";

type CodeBlockProps = {
  title: React.ReactNode;
  data: object;
  prettifyConfig?: PrettifyConfig;
  preserveKey?: string;
  search?: string;
  withSearch?: boolean;
  /**
   * Offers a toggle that hides keys whose value is null, at any depth, when
   * the data has such keys. Hiding is only visual: Copy and search still see
   * every field. With preserveKey the choice is remembered for this panel,
   * like the YAML/JSON mode.
   */
  withHideNulls?: boolean;
  defaultOpen?: boolean;
  /** Controlled open state. Omit to let the block own it. */
  open?: boolean;
  disabled?: boolean;
  className?: string;
  quickFilterSection?: QuickFilterSection;
  /** Notified when the user toggles the section. Never called on mount. */
  onOpenChange?: (open: boolean) => void;
  testId?: string;
};

const CodeBlock: React.FC<CodeBlockProps> = ({
  title,
  data,
  prettifyConfig,
  preserveKey,
  search,
  withSearch,
  withHideNulls,
  defaultOpen = true,
  open,
  disabled,
  className,
  quickFilterSection,
  onOpenChange,
  testId,
}) => {
  const [uncontrolledIsOpen, setUncontrolledIsOpen] = useState(defaultOpen);
  const isOpen = open ?? uncontrolledIsOpen;
  const [localSearch, setLocalSearch] = useState("");
  const [isSearchExpanded, setIsSearchExpanded] = useState(false);

  const api = useQuickAttributeFilter();
  // Per-attribute "filter by this" affordance, scoped to this section. Only
  // wired when a quick-filter provider is present (i.e. the Logs page).
  const quickFilter = useMemo<QuickFilterCodeConfig | undefined>(() => {
    if (!quickFilterSection || !api) return undefined;
    return {
      canFilter: (path) => api.canFilter(quickFilterSection, path),
      onFilter: (path, value) => api.filter(quickFilterSection, path, value),
      hint: api.hint,
    };
  }, [api, quickFilterSection]);

  const [localHideNullValues, setLocalHideNullValues] = useState(false);
  const [preservedHideNullValues, setPreservedHideNullValues] =
    useLocalStorageState<boolean>(
      `${preserveKey ?? UNUSED_SYNTAX_HIGHLIGHTER_KEY}-hide-null-values`,
      { defaultValue: false },
    );
  const [hideNullValues, setHideNullValues] = preserveKey
    ? [preservedHideNullValues, setPreservedHideNullValues]
    : [localHideNullValues, setLocalHideNullValues];

  const { mode, setMode } = useSyntaxHighlighterMode(
    prettifyConfig,
    preserveKey,
  );
  const rawCode = useSyntaxHighlighterCode(data, mode, prettifyConfig);

  // Pretty mode renders the messages, not the raw fields, so the toggle is
  // only offered when the block shows YAML or JSON (including Pretty's YAML
  // fallback for data that can't be prettified).
  const nullCount = useMemo(
    () =>
      withHideNulls && rawCode.mode !== MODE_TYPE.pretty
        ? countNullValues(data)
        : 0,
    [withHideNulls, rawCode.mode, data],
  );
  const canHideNulls = nullCount > 0;

  const effectiveSearch = localSearch || search;
  // Nulls come back while searching, so a search never misses a logged field
  const isHidingNulls = canHideNulls && hideNullValues && !effectiveSearch;

  // Built in the mode already shown: without its nulls the data may become
  // prettifiable, and hiding them must not switch the block to Pretty
  const code = useMemo(
    () =>
      isHidingNulls
        ? generateSyntaxHighlighterCode(
            omitNullValues(data),
            rawCode.mode,
            prettifyConfig,
          )
        : rawCode,
    [isHidingNulls, data, prettifyConfig, rawCode],
  );
  const options = useSyntaxHighlighterOptions(
    prettifyConfig,
    rawCode.canBePrettified,
  );

  const handleToggle = () => {
    if (disabled) return;
    const nextIsOpen = !isOpen;
    // Only when this block owns the state, so no shadow copy can drift.
    if (open === undefined) setUncontrolledIsOpen(nextIsOpen);
    onOpenChange?.(nextIsOpen);
  };

  return (
    <div
      data-testid={testId}
      className={cn(
        "overflow-hidden rounded-md border border-border bg-soft-background",
        isOpen && "pb-2",
        className,
      )}
    >
      <div
        className={cn(
          "flex h-8 items-center border-b px-2",
          isOpen ? "border-border" : "border-transparent",
        )}
      >
        <button
          type="button"
          aria-expanded={isOpen}
          aria-disabled={disabled ? true : undefined}
          onClick={handleToggle}
          className={cn(
            "flex h-full min-w-0 flex-1 items-center gap-1 text-left",
            disabled
              ? "cursor-not-allowed opacity-60"
              : "cursor-pointer hover:opacity-80",
          )}
        >
          <ChevronDown
            className={cn(
              "size-3.5 shrink-0 text-light-slate transition-transform duration-200",
              !isOpen && "-rotate-90",
            )}
          />
          <span className="comet-body-xs-accented truncate text-muted-slate">
            {title}
          </span>
        </button>
        <div className="relative flex shrink-0 items-center gap-2">
          <CodeBlockModeSelect
            value={code.mode}
            options={options}
            onChange={(value) => setMode(value as MODE_TYPE)}
          />
          {canHideNulls && (
            <CodeBlockHideNulls
              hidden={hideNullValues}
              // The open search box only covers the mode select without the label
              hiddenCount={isHidingNulls && !isSearchExpanded ? nullCount : 0}
              isSearching={Boolean(effectiveSearch)}
              onChange={setHideNullValues}
            />
          )}
          {withSearch && (
            <CodeBlockSearch
              searchValue={localSearch}
              onSearch={setLocalSearch}
              isExpanded={isSearchExpanded}
              onExpandedChange={setIsSearchExpanded}
            />
          )}
          {/* Always the full data, nulls included */}
          <CodeBlockCopy text={rawCode.message} />
        </div>
      </div>
      <div className={cn("pt-2", !isOpen && "hidden")}>
        <CodeBlockBody
          code={code}
          searchValue={effectiveSearch}
          quickFilter={quickFilter}
        />
      </div>
    </div>
  );
};

export default CodeBlock;
