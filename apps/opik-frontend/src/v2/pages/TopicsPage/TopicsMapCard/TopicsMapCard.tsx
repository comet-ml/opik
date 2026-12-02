import React, { createContext, useContext, useId } from "react";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";

// The card's title id, so the section is named by its heading without a page-wide id.
const TitleIdContext = createContext<string | undefined>(undefined);

type TopicsMapCardRootProps = {
  children: React.ReactNode;
};

const TopicsMapCardRoot: React.FC<TopicsMapCardRootProps> = ({ children }) => {
  const titleId = useId();
  return (
    <TitleIdContext.Provider value={titleId}>
      <section
        aria-labelledby={titleId}
        className="flex min-w-0 flex-col gap-1.5 rounded-md border bg-background px-4 py-3"
      >
        {children}
      </section>
    </TitleIdContext.Provider>
  );
};

type TopicsMapCardHeaderProps = {
  label?: string;
  // Marks the label as a warning and explains it on hover or focus.
  labelWarning?: string;
  children?: React.ReactNode;
};

const TopicsMapCardHeader: React.FC<TopicsMapCardHeaderProps> = ({
  label,
  labelWarning,
  children,
}) => {
  const titleId = useContext(TitleIdContext);
  return (
    <div className="flex min-h-6 items-center justify-between gap-2">
      <div className="flex min-w-0 items-baseline gap-1.5 px-0.5 pb-0.5">
        <h2
          id={titleId}
          className="comet-body-s-accented shrink-0 text-foreground"
        >
          Last 30 days
        </h2>
        {label && !labelWarning && (
          <span className="comet-body-xs truncate text-light-slate">
            {label}
          </span>
        )}
        {label && labelWarning && (
          <TooltipWrapper content={labelWarning}>
            <span
              tabIndex={0}
              aria-description={labelWarning}
              className="comet-body-xs truncate text-warning-box-text"
            >
              {label}
            </span>
          </TooltipWrapper>
        )}
      </div>
      {children}
    </div>
  );
};

const TopicsMapCard = Object.assign(TopicsMapCardRoot, {
  Header: TopicsMapCardHeader,
});

export default TopicsMapCard;
