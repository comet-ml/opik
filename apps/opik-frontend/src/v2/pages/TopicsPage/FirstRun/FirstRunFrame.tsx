import React from "react";
import TopicsMapCard from "@/v2/pages/TopicsPage/TopicsMapCard/TopicsMapCard";
import FirstRunIcon from "@/v2/pages/TopicsPage/FirstRun/FirstRunIcon";

type FirstRunFrameRootProps = {
  label?: string;
  children: React.ReactNode;
};

// Keeps the map's frame and title while there is no map; the panel is not shown.
const FirstRunFrameRoot: React.FC<FirstRunFrameRootProps> = ({
  label,
  children,
}) => (
  <div className="px-4 pb-6">
    <TopicsMapCard>
      <TopicsMapCard.Header label={label} />
      <div className="flex flex-col items-center gap-3 rounded-md border border-dashed bg-soft-background px-6 py-14 text-center">
        {children}
      </div>
    </TopicsMapCard>
  </div>
);

const FirstRunTitle: React.FC<{ children: React.ReactNode }> = ({
  children,
}) => <h3 className="comet-body-s-accented text-foreground">{children}</h3>;

const FirstRunText: React.FC<{ children: React.ReactNode }> = ({
  children,
}) => (
  <p className="comet-body-xs max-w-[440px] text-muted-slate">{children}</p>
);

const FirstRunFrame = Object.assign(FirstRunFrameRoot, {
  Icon: FirstRunIcon,
  Title: FirstRunTitle,
  Text: FirstRunText,
});

export default FirstRunFrame;
