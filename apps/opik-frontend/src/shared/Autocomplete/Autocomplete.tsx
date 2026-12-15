import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Command as CommandPrimitive } from "cmdk";
import debounce from "lodash/debounce";
import isFunction from "lodash/isFunction";
import { X } from "lucide-react";

import { cn } from "@/lib/utils";
import {
  Command,
  CommandEmpty,
  CommandGroup,
  CommandItem,
  CommandList,
} from "@/ui/command";
import { Input, InputProps } from "@/ui/input";
import { Skeleton } from "@/ui/skeleton";
import { Popover, PopoverAnchor, PopoverContent } from "@/ui/popover";
import { Button } from "@/ui/button";

type Props<T extends string> = {
  "aria-labelledby"?: string;
  value: T;
  onValueChange: (value: T) => void;
  onPick?: (value: T) => void;
  items: T[];
  hasError?: boolean;
  isLoading?: boolean;
  emptyMessage?: string;
  placeholder?: string;
  delay?: number;
  dimension?: InputProps["dimension"];
  className?: string;
};

const AutoComplete = <T extends string>({
  "aria-labelledby": ariaLabelledBy,
  value,
  onValueChange,
  onPick,
  items,
  hasError,
  isLoading,
  emptyMessage = "No items found",
  placeholder = "Search...",
  delay = 300,
  dimension,
  className,
}: Props<T>) => {
  const [open, setOpen] = useState(false);
  const [localValue, setLocalValue] = useState<T | undefined>(
    value || ("" as T),
  );

  const isFocusedRef = useRef(false);
  const pendingValueRef = useRef<T | undefined>(undefined);
  const valueChangeCallbackRef = useRef<((value: T) => void) | undefined>(
    onValueChange,
  );

  useEffect(() => {
    valueChangeCallbackRef.current = onValueChange;
  }, [onValueChange]);

  const handleDebouncedValueChange = useMemo(
    () =>
      debounce((val: T) => {
        if (isFunction(valueChangeCallbackRef.current))
          valueChangeCallbackRef.current(val);
      }, delay),
    [delay],
  );

  useEffect(() => {
    if (!isFocusedRef.current) {
      setLocalValue(value);
    } else {
      pendingValueRef.current = value;
    }
  }, [value]);

  useEffect(() => {
    return () => {
      handleDebouncedValueChange.cancel();
    };
  }, [handleDebouncedValueChange]);

  const handleValueChange = useCallback(
    (newValue: string) => {
      const typedValue = newValue as T;
      setLocalValue(typedValue);
      handleDebouncedValueChange(typedValue);
    },
    [handleDebouncedValueChange],
  );

  const handleFocus = useCallback(() => {
    isFocusedRef.current = true;
    setOpen(true);
  }, []);

  const handleBlur = useCallback(() => {
    isFocusedRef.current = false;

    handleDebouncedValueChange.flush();

    if (localValue !== pendingValueRef.current) {
      setLocalValue(pendingValueRef.current);
      pendingValueRef.current = undefined;
    }
  }, [handleDebouncedValueChange, localValue]);

  const handleKeyDown = useCallback((e: React.KeyboardEvent) => {
    if (e.key === "Escape") {
      setOpen(false);
      if (e.target && "blur" in e.target) {
        (e.target as HTMLElement).blur();
      }
    } else {
      setOpen(true);
    }
  }, []);

  const handleClear = useCallback(
    (e: React.MouseEvent) => {
      e.stopPropagation();

      const emptyValue = "" as T;
      setLocalValue(emptyValue);
      onValueChange(emptyValue);
    },
    [onValueChange],
  );

  const displayValue = localValue ?? value ?? ("" as T);
  const showClearButton = Boolean(displayValue);

  return (
    <div className="relative flex items-center">
      <Popover open={open} onOpenChange={setOpen}>
        <Command shouldFilter={false}>
          <PopoverAnchor asChild>
            <CommandPrimitive.Input
              asChild
              onValueChange={handleValueChange}
              onKeyDown={handleKeyDown}
              onFocus={handleFocus}
              onBlur={handleBlur}
            >
              <Input
                // cmdk keeps focus by finding the input through the id it
                // generates, so a caller's label names the input this way
                // instead of through an id of its own.
                {...(ariaLabelledBy && { "aria-labelledby": ariaLabelledBy })}
                // Given to cmdk, a value set from outside (another field
                // filling this one) would move the focus here from whichever
                // cmdk input has it, so cmdk only sees what is typed.
                value={displayValue}
                dimension={dimension}
                className={cn(
                  { "border-destructive": hasError },
                  showClearButton && "pr-7",
                  className,
                )}
                placeholder={placeholder}
              />
            </CommandPrimitive.Input>
          </PopoverAnchor>
          {!open && <CommandList aria-hidden="true" className="hidden" />}
          <PopoverContent
            asChild
            onOpenAutoFocus={(e) => e.preventDefault()}
            onInteractOutside={(e) => {
              if (
                e.target instanceof Element &&
                e.target.hasAttribute("cmdk-input")
              ) {
                e.preventDefault();
              }
            }}
            className="w-[--radix-popover-trigger-width] min-w-64 p-0"
          >
            <CommandList onWheel={(e) => e.stopPropagation()}>
              {isLoading && (
                <CommandPrimitive.Loading>
                  <div className="p-1">
                    <Skeleton className="h-6 w-full" />
                  </div>
                </CommandPrimitive.Loading>
              )}
              {items.length > 0 && !isLoading ? (
                <CommandGroup>
                  {items.map((option) => (
                    <CommandItem
                      key={option}
                      value={option}
                      className="items-start"
                      onMouseDown={(e) => e.preventDefault()}
                      onSelect={(inputValue: string) => {
                        const selectedValue = inputValue as T;
                        // Text typed just before the pick is still waiting to be sent, and would replace the pick.
                        handleDebouncedValueChange.cancel();
                        setLocalValue(selectedValue);
                        onValueChange(selectedValue);
                        onPick?.(selectedValue);
                        setOpen(false);
                      }}
                    >
                      <span className="line-clamp-3 break-words">{option}</span>
                    </CommandItem>
                  ))}
                </CommandGroup>
              ) : null}
              {!isLoading ? (
                <CommandEmpty className="comet-body-xs px-3 py-4 text-center text-muted-slate">
                  {emptyMessage}
                </CommandEmpty>
              ) : null}
            </CommandList>
          </PopoverContent>
        </Command>
      </Popover>
      {showClearButton && (
        <Button
          variant="ghost"
          size="icon"
          className="absolute right-1 size-6 shrink-0 text-foreground opacity-50 hover:opacity-100"
          onClick={handleClear}
          tabIndex={-1}
          type="button"
        >
          <X className="size-4" />
        </Button>
      )}
    </div>
  );
};

export default AutoComplete;
