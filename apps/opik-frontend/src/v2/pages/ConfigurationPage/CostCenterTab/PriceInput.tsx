import React, { useRef, useState } from "react";
import { TriangleAlert } from "lucide-react";
import { Input } from "@/ui/input";
import { Button } from "@/ui/button";
import { Popover, PopoverAnchor, PopoverContent } from "@/ui/popover";
import { cn } from "@/lib/utils";
import {
  canonicalPrice,
  looksPerToken,
  perTokenToPerMillion,
} from "@/lib/model-prices";
import { PRICE_UNIT_SUFFIX, formatPrice } from "@/shared/CostBreakdown/format";

const PER_TOKEN_TITLE = "Possibly per token?";

type PriceInputProps = {
  label: string;
  value: string;
  placeholder: string;
  readOnly: boolean;
  hasError: boolean;
  hasWarning?: boolean;
  className?: string;
  onValueChange: (value: string) => void;
};

const PriceInput: React.FC<PriceInputProps> = ({
  label,
  value,
  placeholder,
  readOnly,
  hasError,
  hasWarning = false,
  className,
  onValueChange,
}) => {
  const inputRef = useRef<HTMLInputElement>(null);
  const [isPopupOpen, setIsPopupOpen] = useState(false);
  const [keptValue, setKeptValue] = useState<string>();
  const isSuspicious =
    !readOnly && !hasError && looksPerToken(value) && keptValue !== value;
  const converted = isSuspicious
    ? perTokenToPerMillion(Number(canonicalPrice(value)))
    : "";

  const closePopup = () => {
    setIsPopupOpen(false);
    inputRef.current?.focus();
  };

  return (
    <Popover open={isPopupOpen && isSuspicious} onOpenChange={setIsPopupOpen}>
      <PopoverAnchor asChild>
        <div className="relative">
          {isSuspicious ? (
            <button
              type="button"
              className="absolute left-2.5 top-1/2 flex -translate-y-1/2"
              aria-label={`${label}: possibly per token`}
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
              (isSuspicious || hasWarning) &&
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
        aria-label={PER_TOKEN_TITLE}
        className="w-72"
        onOpenAutoFocus={(event) => event.preventDefault()}
        onCloseAutoFocus={(event) => event.preventDefault()}
        // It opens as the field loses focus, so the focus landing on the next
        // field would close it before it could be read.
        onFocusOutside={(event) => event.preventDefault()}
      >
        <p className="comet-body-s-accented">{PER_TOKEN_TITLE}</p>
        <p className="comet-body-s mt-1 text-muted-slate">
          If so, it converts to{" "}
          <span className="comet-body-s-accented text-foreground">
            {formatPrice(converted)} / 1M tok
          </span>
          .
        </p>
        <div className="mt-3 flex items-center gap-2">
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
      </PopoverContent>
    </Popover>
  );
};

export default PriceInput;
