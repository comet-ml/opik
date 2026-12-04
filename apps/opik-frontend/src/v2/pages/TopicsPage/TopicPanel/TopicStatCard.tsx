import React from "react";

type TopicStatCardProps = {
  icon: React.ComponentType<{ className?: string }>;
  title: string;
  children: React.ReactNode;
};

const TopicStatCard: React.FC<TopicStatCardProps> = ({
  icon: Icon,
  title,
  children,
}) => (
  <div className="flex min-w-0 flex-col gap-0.5 rounded border px-2 py-1.5">
    <dt className="comet-body-xs flex items-center gap-1 text-muted-slate">
      <Icon className="size-3 shrink-0" />
      {title}
    </dt>
    <dd className="flex min-w-0 flex-wrap items-end gap-x-1">{children}</dd>
  </div>
);

export default TopicStatCard;
