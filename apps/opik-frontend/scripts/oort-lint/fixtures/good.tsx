import { Loader } from "lucide-react";
import { SheetContent } from "@/ui/sheet";
import Skeleton from "@/shared/Skeleton/Skeleton";

type Status = "Error" | "NA";

// A color in a comment #5155F5, a <button>, "Error", "NA" and LLM-as-a-Judge are all fine here.
const issue = "fixed in #12345";
const tokens =
  "w-[--radix-popover-trigger-width] bg-[hsl(var(--muted))] w-[calc(100%-2px)] h-[min(80vh,600px)] text-[var(--x)] text-muted-slate";
const keys = { "Error": "Failed", "NA": "N/A" };
const docs = "https://www.comet.com/docs/opik/evaluation/metrics/llm-as-a-judge";

const anchor = (id: number) => `/docs/page#add ${id}#feed &#039;`;

export const deliver = (onDone: () => void) => {
  const confirm = () => onDone();
  return () => confirm();
};

export const isError = (value: Status) => value === "Error" || value !== "NA";

export const pick = (value: string) => {
  switch (value) {
    case "Error":
      return keys["Error"];
    default:
      return issue;
  }
};

export const Good = ({ onConfirm, dialog }: { onConfirm: () => void; dialog: { confirm: () => void } }) => (
  <div className={tokens}>
    <input placeholder="#000000" />
    {"<button> inside a string"}
    <span onClick={() => (onConfirm(), dialog.confirm())}>LLM as a Judge</span>
    <a href={docs}>Error rate</a>
    <Loader />
    <SheetContent />
    <Skeleton />
  </div>
);
