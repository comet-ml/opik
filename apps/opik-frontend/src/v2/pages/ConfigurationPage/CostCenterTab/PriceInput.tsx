import React, { useEffect, useRef, useState } from "react";
import { TriangleAlert } from "lucide-react";
import { Input } from "@/ui/input";
import { Button } from "@/ui/button";
import { Popover, PopoverAnchor, PopoverContent } from "@/ui/popover";
import { cn } from "@/lib/utils";
import {
  canonicalPrice,
  isNearPrice,
  looksPerToken,
  perTokenToPerMillion,
} from "@/lib/model-prices";
import { PRICE_UNIT_SUFFIX, formatPrice } from "@/shared/CostBreakdown/format";

const PER_TOKEN_TITLE = "Possibly per token?";
const WARNING_TITLE = "Check this price";

type PriceInputProps = {
  label: string;
  value: string;
  placeholder: string;
  readOnly: boolean;
  hasError: boolean;
  warnings?: string[];
  builtInPrice?: string;
  className?: string;
  onValueChange: (value: string) => void;
  onUseBuiltIn?: () => void;
};

const NO_WARNINGS: string[] = [];

const PriceInput: React.FC<PriceInputProps> = ({
  label,
  value,
  placeholder,
  readOnly,
  hasError,
  warnings = NO_WARNINGS,
  builtInPrice,
  className,
  onValueChange,
  onUseBuiltIn,
}) => {
  const inputRef = useRef<HTMLInputElement>(null);
  const [isPopupOpen, setIsPopupOpen] = useState(false);
  const [keptValue, setKeptValue] = useState<string>();
  const [warningKeptValue, setWarningKeptValue] = useState<string>();
  const isSuspicious =
    !readOnly && !hasError && looksPerToken(value) && keptValue !== value;
  const isWarned =
    !readOnly && !hasError && warnings.length > 0 && warningKeptValue !== value;
  const hasAlert = isSuspicious || isWarned;
  const converted = perTokenToPerMillion(Number(canonicalPrice(value)));
  // A price far from the built-in one is often that price typed per token, but
  // the same warning fires for one far above it, where converting is no fix.
  const canConvertWarned = isNearPrice(converted, builtInPrice);
  const title = isSuspicious ? PER_TOKEN_TITLE : WARNING_TITLE;
  const warningsText = warnings.join("\n");

  // The save's check returns these, so the reason the save stopped opens next to the price it is about. Keyed on the
  // text: the drawer hands a new array on every render, which would reopen a popover just closed.
  useEffect(() => {
    if (warningsText) setIsPopupOpen(true);
  }, [warningsText]);

  const closePopup = () => {
    setIsPopupOpen(false);
    inputRef.current?.focus();
  };

  const convertButton = (
    <Button
      size="sm"
      variant="outline"
      onClick={() => {
        onValueChange(converted);
        closePopup();
      }}
    >
      Convert
    </Button>
  );

  return (
    <Popover open={isPopupOpen && hasAlert} onOpenChange={setIsPopupOpen}>
      <PopoverAnchor asChild>
        <div className="relative">
          {hasAlert ? (
            <button
              type="button"
              className="absolute left-2.5 top-1/2 flex -translate-y-1/2"
              aria-label={`${label}: ${
                isSuspicious ? "possibly per token" : "check this price"
              }`}
              onClick={() => setIsPopupOpen(true)}
            >
              <TriangleAlert className="size-3.5 text-warning-box-icon-bg" />
            </button>
          ) : (
            <span className="comet-body-s pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-muted-slate">
              $
            </span>
          )}
          <Input
            ref={inputRef}
            dimension="sm"
            className={cn(
              "pl-7 pr-16",
              hasAlert &&
                "border-warning-box-icon-bg focus-visible:border-warning-box-icon-bg",
              className,
            )}
            aria-label={`${label} price per 1M tokens`}
            placeholder={placeholder}
            value={value}
            readOnly={readOnly}
            onFocus={() => setIsPopupOpen(false)}
            onBlur={() => setIsPopupOpen(isSuspicious)}
            onChange={(event) => onValueChange(event.target.value)}
          />
          <span className="comet-body-xs pointer-events-none absolute right-3 top-1/2 -translate-y-1/2 text-light-slate">
            {PRICE_UNIT_SUFFIX}
          </span>
        </div>
      </PopoverAnchor>
      <PopoverContent
        align="start"
        aria-label={title}
        className="w-72"
        onOpenAutoFocus={(event) => event.preventDefault()}
        onCloseAutoFocus={(event) => event.preventDefault()}
        // It opens as the field loses focus, so the focus landing on the next
        // field would close it before it could be read.
        onFocusOutside={(event) => event.preventDefault()}
      >
        <p className="comet-body-s-accented">{title}</p>
        {isSuspicious ? (
          <>
            <p className="comet-body-s mt-1 text-muted-slate">
              If so, it converts to{" "}
              <span className="comet-body-s-accented text-foreground">
                {formatPrice(converted)} / 1M tok
              </span>
              .
            </p>
            <div className="mt-3 flex items-center gap-2">
              {convertButton}
              <Button
                size="sm"
                variant="ghost"
                onClick={() => {
                  setKeptValue(value);
                  closePopup();
                }}
              >
                Keep as is
              </Button>
            </div>
          </>
        ) : (
          <>
            {warnings.map((warning) => (
              <p key={warning} className="comet-body-s mt-1 text-muted-slate">
                {warning}
              </p>
            ))}
            <div className="mt-3 flex items-center gap-2">
              {canConvertWarned
                ? convertButton
                : onUseBuiltIn && (
                    <Button
                      size="sm"
                      variant="outline"
                      onClick={() => {
                        onUseBuiltIn();
                        closePopup();
                      }}
                    >
                      Use built-in
                    </Button>
                  )}
              <Button
                size="sm"
                variant="ghost"
                onClick={() => {
                  setWarningKeptValue(value);
                  closePopup();
                }}
              >
                Keep as is
              </Button>
            </div>
          </>
        )}
      </PopoverContent>
    </Popover>
  );
};

export default PriceInput;
