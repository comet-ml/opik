import React from "react";

type FirstRunIconProps = {
  icon: React.ComponentType<{ className?: string }>;
};

const FirstRunIcon: React.FC<FirstRunIconProps> = ({ icon: Icon }) => (
  <span className="flex size-9 items-center justify-center rounded-full border bg-background">
    <Icon className="size-3.5 text-muted-slate" />
  </span>
);

export default FirstRunIcon;
