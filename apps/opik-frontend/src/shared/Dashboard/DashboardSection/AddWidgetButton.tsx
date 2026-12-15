import React from "react";
import { Plus } from "lucide-react";
import { Button } from "@/ui/button";

interface AddWidgetButtonProps {
  onAddWidget: () => void;
}

const AddWidgetButton: React.FC<AddWidgetButtonProps> = ({ onAddWidget }) => (
  <Button
    variant="outline"
    size="sm"
    onClick={(e) => {
      e.stopPropagation();
      onAddWidget();
    }}
    className="gap-1.5"
  >
    <Plus className="size-3.5" />
    Add widget
  </Button>
);

export default AddWidgetButton;
