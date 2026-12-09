import React from "react";
import { Plus } from "lucide-react";

import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { Button } from "@/ui/button";

type SidebarActionButtonProps = {
  label: string;
  onClick: () => void;
};

const SidebarActionButton: React.FC<SidebarActionButtonProps> = ({
  label,
  onClick,
}) => (
  <TooltipWrapper content={label}>
    <Button
      variant="minimal"
      size="icon-4xs"
      aria-label={label}
      onClick={onClick}
    >
      <Plus />
    </Button>
  </TooltipWrapper>
);

export default SidebarActionButton;
