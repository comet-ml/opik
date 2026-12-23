import { cva, type VariantProps } from "class-variance-authority";

// compact: 32px rows with 4px gaps and a plain trace id; the provider gives way first when the row is narrow.
const variant = (default_: string, compact: string) => ({
  variants: { variant: { default: default_, compact } },
  defaultVariants: { variant: "default" as const },
});

export const traceSampleListVariants = cva(
  "flex flex-col",
  variant("gap-1.5", "gap-1"),
);

export const traceSampleSkeletonVariants = cva(
  "w-full",
  variant("h-9 rounded-md", "h-8 rounded"),
);

export const traceSampleRowVariants = cva(
  "comet-body-xs flex w-full items-center border border-border text-left transition-colors hover:border-primary hover:bg-muted/50",
  variant("gap-4 rounded-md px-3 py-2", "h-8 min-w-0 gap-1 rounded px-2"),
);

export const traceSampleCellVariants = cva("", variant("", "shrink-0"));

export const traceSampleIdVariants = cva(
  "",
  variant("comet-body-xs-accented", "comet-body-xs shrink-0"),
);

export const traceSampleIdIconVariants = cva(
  "",
  variant("text-[var(--chart-violet)]", "text-muted-slate"),
);

export const traceSampleProviderVariants = cva(
  "",
  variant("", "min-w-0 overflow-hidden"),
);

export type TraceSampleRowsVariant = NonNullable<
  VariantProps<typeof traceSampleRowVariants>["variant"]
>;
