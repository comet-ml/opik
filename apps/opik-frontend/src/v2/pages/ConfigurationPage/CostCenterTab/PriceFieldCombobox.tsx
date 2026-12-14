import React, { useRef, useState } from "react";
import { Command as CommandPrimitive } from "cmdk";
import { ChevronDown } from "lucide-react";
import { Command, CommandGroup, CommandItem, CommandList } from "@/ui/command";
import { Input } from "@/ui/input";
import { Popover, PopoverAnchor, PopoverContent } from "@/ui/popover";
import { cn } from "@/lib/utils";

export type PriceFieldOption = {
  value: string;
  label: string;
  detail: string;
  disabled?: boolean;
};

export type PriceFieldGroup = {
  heading: string;
  options: PriceFieldOption[];
  isMatch?: boolean;
};

type PriceFieldComboboxProps = {
  label: string;
  value: string;
  groups: PriceFieldGroup[];
  hasError?: boolean;
  autoFocus?: boolean;
  onValueChange: (value: string) => void;
  onPick: (option: PriceFieldOption) => void;
  onCommit: () => void;
};

export const TYPE_ANY_KEY = "You can type any usage key your spans report.";

const PriceFieldCombobox: React.FC<PriceFieldComboboxProps> = ({
  label,
  value,
  groups,
  hasError,
  autoFocus,
  onValueChange,
  onPick,
  onCommit,
}) => {
  const [open, setOpen] = useState(false);
  const inputRef = useRef<HTMLInputElement>(null);
  const toggleRef = useRef<HTMLButtonElement>(null);
  const shown = groups.filter((group) => group.options.length > 0);
  const hasMatches = shown.some((group) => group.isMatch !== false);

  return (
    <div className="relative flex items-center">
      <Popover open={open} onOpenChange={setOpen}>
        {/* cmdk names its input with aria-labelledby, which an aria-label on the input can't override. */}
        <Command shouldFilter={false} loop label={label}>
          <PopoverAnchor asChild>
            <CommandPrimitive.Input
              asChild
              onValueChange={onValueChange}
              onFocus={() => setOpen(true)}
              onBlur={onCommit}
              onKeyDown={(event) => {
                if (event.key !== "Escape" && event.key !== "Tab") {
                  setOpen(true);
                }
              }}
            >
              <Input
                ref={inputRef}
                dimension="sm"
                autoFocus={autoFocus}
                className={cn(
                  "pr-8 font-mono",
                  hasError && "border-destructive",
                )}
                placeholder="Type a field or usage key"
                value={value}
              />
            </CommandPrimitive.Input>
          </PopoverAnchor>
          {!open && <CommandList aria-hidden="true" className="hidden" />}
          <PopoverContent
            asChild
            align="start"
            onOpenAutoFocus={(event) => event.preventDefault()}
            onInteractOutside={(event) => {
              const target = event.target as Node;
              if (
                inputRef.current?.contains(target) ||
                toggleRef.current?.contains(target)
              ) {
                event.preventDefault();
              }
            }}
            className="w-[--radix-popover-trigger-width] min-w-72 p-0"
          >
            <CommandList
              label="Fields to price"
              onWheel={(event) => event.stopPropagation()}
            >
              {shown.map((group) => (
                <CommandGroup key={group.heading} heading={group.heading}>
                  {group.options.map((option) => (
                    <CommandItem
                      key={option.value}
                      value={option.value}
                      disabled={option.disabled}
                      className="flex-col items-start gap-0"
                      onMouseDown={(event) => event.preventDefault()}
                      onSelect={() => {
                        onPick(option);
                        setOpen(false);
                      }}
                    >
                      <span className="comet-body-s break-all">
                        {option.label}
                      </span>
                      <span className="comet-body-xs break-all text-muted-slate">
                        {option.detail}
                      </span>
                    </CommandItem>
                  ))}
                </CommandGroup>
              ))}
              <p className="comet-body-xs border-t px-3 py-2 text-muted-slate">
                {hasMatches ? TYPE_ANY_KEY : `No matches. ${TYPE_ANY_KEY}`}
              </p>
            </CommandList>
          </PopoverContent>
        </Command>
      </Popover>
      <button
        ref={toggleRef}
        type="button"
        tabIndex={-1}
        aria-label="Show field suggestions"
        className="absolute right-2 flex text-light-slate"
        onMouseDown={(event) => event.preventDefault()}
        onClick={() => {
          inputRef.current?.focus();
          setOpen((current) => !current);
        }}
      >
        <ChevronDown className="size-4" />
      </button>
    </div>
  );
};

export default PriceFieldCombobox;
