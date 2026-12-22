import * as React from "react";
import { Card } from "@/ui/card";
import { cn } from "@/lib/utils";

const SectionCardRoot = React.forwardRef<
  HTMLDivElement,
  React.HTMLAttributes<HTMLDivElement>
>(({ className, ...props }, ref) => (
  <Card
    ref={ref}
    className={cn("flex flex-col gap-2 p-3 shadow-none", className)}
    {...props}
  />
));
SectionCardRoot.displayName = "SectionCard";

const SectionCardHeader = React.forwardRef<
  HTMLDivElement,
  React.HTMLAttributes<HTMLDivElement>
>(({ className, ...props }, ref) => (
  <div
    ref={ref}
    className={cn("flex items-center gap-2", className)}
    {...props}
  />
));
SectionCardHeader.displayName = "SectionCard.Header";

const SectionCardTitle = React.forwardRef<
  HTMLDivElement,
  React.HTMLAttributes<HTMLDivElement>
>(({ className, ...props }, ref) => (
  <div
    ref={ref}
    className={cn("comet-body-xs-accented text-muted-slate", className)}
    {...props}
  />
));
SectionCardTitle.displayName = "SectionCard.Title";

const SectionCardActions = React.forwardRef<
  HTMLDivElement,
  React.HTMLAttributes<HTMLDivElement>
>(({ className, ...props }, ref) => (
  <div
    ref={ref}
    className={cn("ml-auto flex items-center gap-1", className)}
    {...props}
  />
));
SectionCardActions.displayName = "SectionCard.Actions";

const SectionCard = Object.assign(SectionCardRoot, {
  Header: SectionCardHeader,
  Title: SectionCardTitle,
  Actions: SectionCardActions,
});

export default SectionCard;
