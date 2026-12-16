import React from "react";
import * as AccordionPrimitive from "@radix-ui/react-accordion";
import { ChevronRight } from "lucide-react";
import { Accordion, AccordionContent, AccordionItem } from "@/ui/accordion";
import { PrettyLLMMessageThinkingBlockProps } from "./types";

// The model's reasoning, collapsed by default so it does not compete with the answer. Plain text, since
// reasoning such as "17*23 = 17*20" reads wrong once markdown turns the asterisks into emphasis.
const PrettyLLMMessageThinkingBlock: React.FC<PrettyLLMMessageThinkingBlockProps> =
  React.memo(({ text, className }) => (
    // Keyed by the text: the viewer reuses this block for the next trace's thinking, which must start collapsed
    <Accordion key={text} type="single" collapsible className={className}>
      <AccordionItem value="thinking" className="border-none">
        {/* A native button, so the toggle is reachable and operable from the keyboard */}
        <AccordionPrimitive.Header className="flex">
          <AccordionPrimitive.Trigger className="flex w-fit select-none items-center gap-1 rounded-sm text-muted-slate transition-colors hover:text-foreground [&[data-state=open]>svg]:rotate-90">
            <ChevronRight className="size-3.5 transition-transform duration-200" />
            <span className="comet-body-xs-accented">Thinking</span>
          </AccordionPrimitive.Trigger>
        </AccordionPrimitive.Header>
        <AccordionContent className="ml-[6px] border-l pb-0 pl-3 pt-1">
          <div className="max-h-[500px] overflow-auto whitespace-pre-wrap break-words text-sm text-muted-slate">
            {text}
          </div>
        </AccordionContent>
      </AccordionItem>
    </Accordion>
  ));

PrettyLLMMessageThinkingBlock.displayName = "PrettyLLMMessageThinkingBlock";

export default PrettyLLMMessageThinkingBlock;
