import React from "react";
import { cn } from "@/lib/utils";

type TopicsGridProps = React.HTMLAttributes<HTMLDivElement> & {
  // Two columns, the map then the panel; else one.
  isWide: boolean;
};

const TopicsGrid: React.FC<TopicsGridProps> = ({
  isWide,
  className,
  ...props
}) => (
  <div
    className={cn(
      "grid grid-cols-1 items-start gap-4 px-4 pb-6",
      isWide && "grid-cols-[minmax(0,576fr)_minmax(0,528fr)]",
      className,
    )}
    {...props}
  />
);

export default TopicsGrid;
