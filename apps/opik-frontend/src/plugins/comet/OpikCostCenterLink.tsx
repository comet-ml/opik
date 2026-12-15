import React from "react";
import useCostCenterUrl from "@/plugins/comet/useCostCenterUrl";
import { Button } from "@/ui/button";

export type OpikCostCenterLinkProps = {
  label: string;
  fallback: React.ReactNode;
  onClick?: () => void;
};

const OpikCostCenterLink: React.FC<OpikCostCenterLinkProps> = ({
  label,
  fallback,
  onClick,
}) => {
  const costCenterUrl = useCostCenterUrl();

  if (!costCenterUrl) {
    return fallback;
  }

  return (
    <Button variant="link" size="2xs" className="justify-start px-0" asChild>
      <a
        href={costCenterUrl}
        target="_blank"
        rel="noopener noreferrer"
        onClick={onClick}
      >
        {label}
      </a>
    </Button>
  );
};

export default OpikCostCenterLink;
