import React from "react";

type TopicMetricProps = {
  icon: React.ComponentType<{ className?: string }>;
  children: React.ReactNode;
  // Its place in the order a full tile drops its items, see useDropOverflow.
  dropOrder?: number;
};

const TopicMetric: React.FC<TopicMetricProps> = ({
  icon: Icon,
  children,
  dropOrder,
}) => (
  <span
    data-drop={dropOrder}
    className="flex items-center gap-0.5 whitespace-nowrap text-[10px] leading-[14px] text-muted-slate"
  >
    <Icon className="size-2.5 shrink-0" />
    <span>{children}</span>
  </span>
);

export default TopicMetric;
