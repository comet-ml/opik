import React, { useCallback, useMemo, useRef, useState } from "react";
import { ChevronRight, Search, Settings2, X } from "lucide-react";
import {
  Select,
  SelectContent,
  SelectGroup,
  SelectItem,
  SelectLabel,
  SelectSeparator,
  SelectTrigger,
  SelectValue,
} from "@/ui/select";
import { ArrowScrollArea } from "@/ui/arrow-scroll-area";
import { ListAction } from "@/ui/list-action";
import { Button } from "@/ui/button";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { Input } from "@/ui/input";
import { Popover, PopoverContent, PopoverTrigger } from "@/ui/popover";
import { cn } from "@/lib/utils";
import { COMPOSED_PROVIDER_TYPE, PROVIDER_MODEL_TYPE } from "@/types/providers";
import useAppStore from "@/store/AppStore";
import useProviderKeys from "@/api/provider-keys/useProviderKeys";
import useLLMProviderModelsData from "@/hooks/useLLMProviderModelsData";
import ManageAIProviderDialog from "@/v2/pages-shared/llm/ManageAIProviderDialog/ManageAIProviderDialog";
import { useModelOptions } from "@/v2/pages-shared/llm/PromptModelSelect/useModelOptions";
import { usePermissions } from "@/contexts/PermissionsContext";

interface OptimizationModelSelectProps {
  value: PROVIDER_MODEL_TYPE | "";
  onChange: (value: PROVIDER_MODEL_TYPE) => void;
  hasError?: boolean;
  disabled?: boolean;
  // Render the trigger at the compact (h-8) size used in dense popovers.
  compact?: boolean;
  // When no explicit model is chosen, the field reads "Same as prompt" instead
  // of the empty placeholder (the optimizer inherits the prompt model).
  inheritedModel?: PROVIDER_MODEL_TYPE | "";
  // When provided and a model is selected, an inline × clears the field back to
  // the inherited prompt model (mirrors the playground's clearable selects).
  onClear?: () => void;
}

const OptimizationModelSelect: React.FC<OptimizationModelSelectProps> = ({
  value,
  onChange,
  hasError,
  disabled = false,
  compact = false,
  inheritedModel = "",
  onClear,
}) => {
  const resetDialogKeyRef = useRef(0);
  const inputRef = useRef<HTMLInputElement>(null);
  const [filterValue, setFilterValue] = useState("");
  const [openProviderMenu, setOpenProviderMenu] =
    useState<COMPOSED_PROVIDER_TYPE | null>(null);
  const [isSelectOpen, setIsSelectOpen] = useState(false);
  const [openConfigDialog, setOpenConfigDialog] = useState(false);

  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { providerModels, getModelUnavailableReason, openRouterRegion } =
    useLLMProviderModelsData();

  const {
    permissions: { canUpdateAIProviders },
  } = usePermissions();

  const { data } = useProviderKeys({ workspaceName }, { staleTime: 1000 });

  const configuredProvidersList = useMemo(
    () => data?.content ?? [],
    [data?.content],
  );

  const { freeModelOption, groupOptions, filteredFreeModel, filteredGroups } =
    useModelOptions(
      configuredProvidersList,
      providerModels,
      filterValue,
      openRouterRegion,
    );

  const resolveInfo = useCallback(
    (modelValue: string) => {
      if (!modelValue) return null;

      if (freeModelOption && modelValue === freeModelOption.value) {
        return {
          icon: freeModelOption.icon,
          label: freeModelOption.label,
          title: freeModelOption.label,
        };
      }

      for (const group of groupOptions) {
        const match = group.options.find((o) => o.value === modelValue);
        if (match) {
          return {
            icon: group.icon,
            label: match.label,
            title: `${group.label} ${match.label}`,
          };
        }
      }
      return { icon: undefined, label: modelValue, title: modelValue };
    },
    [freeModelOption, groupOptions],
  );

  const selectedInfo = useMemo(() => resolveInfo(value), [resolveInfo, value]);
  const unavailableReason = getModelUnavailableReason(value);

  const handleOpenChange = useCallback((open: boolean) => {
    setIsSelectOpen(open);
    setOpenProviderMenu(null);
    if (!open) {
      setFilterValue("");
    }
  }, []);

  const handleKeyDown = (event: React.KeyboardEvent) => {
    if (event.key.length === 1) {
      event.preventDefault();
      setFilterValue((prev) => prev + event.key);
    }
    inputRef.current?.focus();
  };

  const handleManageProviders = useCallback(() => {
    resetDialogKeyRef.current += 1;
    setOpenConfigDialog(true);
  }, []);

  const hasNoProviders =
    !freeModelOption && configuredProvidersList.length === 0;
  const hasNoResults =
    !filteredFreeModel && filteredGroups.length === 0 && filterValue !== "";

  const renderOptions = () => {
    if (hasNoProviders) {
      return (
        <div className="comet-body-s flex h-20 flex-col items-center justify-center gap-1 px-4 text-center text-muted-slate">
          <span>No AI providers configured yet.</span>
          {canUpdateAIProviders ? (
            <Button
              variant="link"
              size="sm"
              className="h-auto p-0"
              onClick={handleManageProviders}
            >
              Configure a provider
            </Button>
          ) : (
            <span>Ask a workspace admin to add one to choose a model.</span>
          )}
        </div>
      );
    }

    if (hasNoResults) {
      return (
        <div className="comet-body-s flex h-20 items-center justify-center text-muted-slate">
          No search results
        </div>
      );
    }

    if (filterValue !== "") {
      const FreeModelIcon = filteredFreeModel?.icon;
      return (
        <>
          {filteredFreeModel && (
            <SelectItem
              value={filteredFreeModel.value}
              className="comet-body-s h-8 justify-center hover:bg-primary-foreground"
            >
              <div className="flex w-full items-center gap-2">
                {FreeModelIcon && <FreeModelIcon className="size-4 shrink-0" />}
                <span>{filteredFreeModel.label}</span>
              </div>
            </SelectItem>
          )}
          {filteredGroups.map((group) => (
            <SelectGroup key={group.label}>
              <SelectLabel className="h-8">{group.label}</SelectLabel>
              {group.options.map((option) => (
                <SelectItem
                  key={option.value}
                  value={option.value}
                  className="h-8 justify-center"
                >
                  {option.label}
                </SelectItem>
              ))}
            </SelectGroup>
          ))}
        </>
      );
    }

    const FreeModelIconNormal = freeModelOption?.icon;
    return (
      <div>
        {freeModelOption && (
          <SelectItem
            value={freeModelOption.value}
            className="comet-body-s h-8 justify-center hover:bg-primary-foreground"
          >
            <div className="flex w-full items-center gap-2">
              {FreeModelIconNormal && (
                <FreeModelIconNormal className="size-4 shrink-0" />
              )}
              <span>{freeModelOption.label}</span>
            </div>
          </SelectItem>
        )}

        {groupOptions.map((group) => (
          <Popover
            key={group.label}
            // The closed list still animates out under the pointer and can re-hover a row.
            open={
              isSelectOpen && group.composedProviderType === openProviderMenu
            }
          >
            <PopoverTrigger asChild>
              <div
                onMouseEnter={() =>
                  setOpenProviderMenu(group.composedProviderType)
                }
                onMouseLeave={() => setOpenProviderMenu(null)}
                className={cn(
                  "comet-body-s flex h-8 w-full items-center gap-2 rounded-sm p-0 pl-2 hover:bg-primary-foreground",
                  {
                    "bg-primary-foreground":
                      group.composedProviderType === openProviderMenu,
                  },
                )}
              >
                <group.icon className="size-4 shrink-0" />
                <span>{group.label}</span>
                <ChevronRight className="ml-auto mr-3 size-4 text-light-slate" />
              </div>
            </PopoverTrigger>

            <PopoverContent
              side="right"
              align="start"
              className="max-h-[400px] overflow-y-auto p-1"
              sideOffset={-5}
              onMouseEnter={() =>
                setOpenProviderMenu(group.composedProviderType)
              }
              hideWhenDetached
            >
              {group.options.map((option) => (
                <SelectItem
                  key={option.value}
                  value={option.value}
                  className="flex h-8 justify-center pr-5 focus:bg-primary-foreground focus:text-foreground"
                >
                  {option.label}
                </SelectItem>
              ))}
            </PopoverContent>
          </Popover>
        ))}
      </div>
    );
  };

  const displayTitle = selectedInfo?.title;
  const Icon = selectedInfo?.icon;

  return (
    <>
      <Select
        value={value || ""}
        onValueChange={onChange}
        onOpenChange={handleOpenChange}
        disabled={disabled}
      >
        <TooltipWrapper content={displayTitle ?? ""}>
          <SelectTrigger
            className={cn(
              "data-[placeholder]:text-light-slate",
              compact ? "h-8 w-full" : "size-full",
              { "border-destructive": hasError },
            )}
          >
            <SelectValue
              placeholder={
                inheritedModel ? "Same as prompt" : "Select an LLM model"
              }
            >
              {displayTitle && (
                <div className="flex items-center gap-2">
                  {Icon && <Icon className="min-w-3.5 text-foreground" />}
                  <span className="truncate">{displayTitle}</span>
                </div>
              )}
            </SelectValue>
            {onClear && value && (
              <span
                role="button"
                tabIndex={0}
                aria-label="Use prompt model"
                className="ml-auto flex shrink-0 items-center text-light-slate hover:text-primary-hover"
                // Clear without opening the select: Radix opens on pointer down,
                // so swallow it there, then clear on click.
                onPointerDown={(e) => {
                  e.preventDefault();
                  e.stopPropagation();
                }}
                onClick={(e) => {
                  e.stopPropagation();
                  onClear();
                }}
                onKeyDown={(e) => {
                  if (e.key === "Enter" || e.key === " ") {
                    e.preventDefault();
                    e.stopPropagation();
                    onClear();
                  }
                }}
              >
                <X className="size-3.5" />
              </span>
            )}
          </SelectTrigger>
        </TooltipWrapper>

        <SelectContent onKeyDown={handleKeyDown} className="p-0">
          <div className="flex h-full flex-col">
            <div className="relative flex h-8 items-center justify-center gap-1 pl-6">
              <Search className="absolute left-2 size-4 text-light-slate" />
              <Input
                ref={inputRef}
                className="outline-0"
                placeholder="Search model"
                value={filterValue}
                variant="ghost"
                dimension="sm"
                onChange={(e) => setFilterValue(e.target.value)}
              />
            </div>
            <SelectSeparator />
            <ArrowScrollArea className="max-h-64 py-1">
              {renderOptions()}
            </ArrowScrollArea>
            {canUpdateAIProviders && (
              <>
                <SelectSeparator />
                <ListAction onClick={handleManageProviders}>
                  <Settings2 className="size-3.5 shrink-0" />
                  Manage AI providers
                </ListAction>
              </>
            )}
          </div>
        </SelectContent>
      </Select>
      {unavailableReason && (
        <span
          className="comet-body-xs mt-1 block text-destructive"
          data-testid="model-unavailable-reason"
        >
          {unavailableReason}
        </span>
      )}
      {canUpdateAIProviders && (
        <ManageAIProviderDialog
          key={resetDialogKeyRef.current}
          configuredProvidersList={configuredProvidersList}
          open={openConfigDialog}
          setOpen={setOpenConfigDialog}
        />
      )}
    </>
  );
};

export default OptimizationModelSelect;
