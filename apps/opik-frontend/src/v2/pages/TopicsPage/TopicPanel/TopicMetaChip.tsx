import React from "react";

type TopicMetaChipProps = {
  icon: React.ComponentType<{ className?: string }>;
  children: React.ReactNode;
};

const TopicMetaChip: React.FC<TopicMetaChipProps> = ({
  icon: Icon,
  children,
}) => (
  <span className="comet-body-xs flex items-center gap-1 whitespace-nowrap text-foreground">
    <Icon className="size-3 shrink-0 text-muted-slate" />
    <span>{children}</span>
  </span>
);

export default TopicMetaChip;
