import React from "react";
import { ExternalLink } from "lucide-react";
import useCostCenterUrl from "@/plugins/comet/useCostCenterUrl";
import { TabsTriggerVariants } from "@/ui/tabs";
import { Tag } from "@/ui/tag";
import { cn } from "@/lib/utils";

export type CostCenterTabTriggerProps = {
  onClick?: () => void;
};

// Looks like a tab, but it's a link: inside Comet the Cost center is EM's admin page, not a tab of this page.
const CostCenterTabTrigger: React.FC<CostCenterTabTriggerProps> = ({
  onClick,
}) => {
  const costCenterUrl = useCostCenterUrl();

  if (!costCenterUrl) {
    return null;
  }

  return (
    <a
      href={costCenterUrl}
      target="_blank"
      rel="noopener noreferrer"
      onClick={onClick}
      className={cn(TabsTriggerVariants({ variant: "underline" }), "gap-1.5")}
    >
      Cost center
      <Tag size="sm" variant="gray">
        Organization
      </Tag>
      <ExternalLink className="size-3.5 text-light-slate" />
    </a>
  );
};

export default CostCenterTabTrigger;
