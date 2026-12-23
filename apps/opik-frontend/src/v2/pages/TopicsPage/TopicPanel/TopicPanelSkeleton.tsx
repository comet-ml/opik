import React from "react";
import { Skeleton } from "@/ui/skeleton";

// The panel's title, two cards, summary, chart and sample rows.
const TopicPanelSkeleton: React.FC = () => (
  <div className="flex min-w-0 flex-col gap-3.5 rounded-md border p-4">
    <Skeleton className="h-5 w-3/5" />
    <div className="grid grid-cols-2 gap-2">
      <Skeleton className="h-[62px] w-full" />
      <Skeleton className="h-[62px] w-full" />
    </div>
    <Skeleton className="h-3 w-[30%]" />
    <Skeleton className="h-2.5 w-full" />
    <Skeleton className="h-2.5 w-[90%]" />
    <Skeleton className="h-2.5 w-[70%]" />
    <Skeleton className="mt-2 h-3 w-[40%]" />
    <Skeleton className="h-[110px] w-full" />
    <Skeleton className="mt-2 h-3 w-[30%]" />
    <Skeleton className="h-[34px] w-full" />
    <Skeleton className="h-[34px] w-full" />
  </div>
);

export default TopicPanelSkeleton;
