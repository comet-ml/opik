import React from "react";
import WarningCallout from "@/shared/WarningCallout/WarningCallout";

type SaveWarningsProps = React.HTMLAttributes<HTMLDivElement> & {
  warnings: string[];
};

const SaveWarnings: React.FC<SaveWarningsProps> = ({ warnings, ...props }) => (
  <WarningCallout {...props}>
    <p className="comet-body-xs-accented">Check these before saving</p>
    <ul className="list-disc space-y-1 pl-5">
      {warnings.map((warning, i) => (
        <li key={i}>{warning}</li>
      ))}
    </ul>
  </WarningCallout>
);

export default SaveWarnings;
