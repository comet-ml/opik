import React from "react";
import { ArrowUpDown } from "lucide-react";
import { useShallow } from "zustand/react/shallow";

import {
  DropdownMenuItem,
  DropdownMenuSub,
  DropdownMenuSubContent,
  DropdownMenuSubTrigger,
} from "@/ui/dropdown-menu";
import {
  useDashboardStore,
  selectMoveWidget,
  selectSections,
} from "@/store/DashboardStore";

type DashboardWidgetMoveMenuItemProps = {
  sectionId: string;
  widgetId: string;
};

const DashboardWidgetMoveMenuItem: React.FunctionComponent<
  DashboardWidgetMoveMenuItemProps
> = ({ sectionId, widgetId }) => {
  const sections = useDashboardStore(useShallow(selectSections));
  const moveWidget = useDashboardStore(selectMoveWidget);
  const otherSections = sections.filter((s) => s.id !== sectionId);

  if (otherSections.length === 0) return null;

  return (
    <DropdownMenuSub>
      <DropdownMenuSubTrigger>
        <ArrowUpDown className="mr-2 size-4" />
        Move to section
      </DropdownMenuSubTrigger>
      <DropdownMenuSubContent>
        {otherSections.map((section) => (
          <DropdownMenuItem
            key={section.id}
            onClick={(e) => {
              e.stopPropagation();
              moveWidget(sectionId, section.id, widgetId);
            }}
          >
            {section.title}
          </DropdownMenuItem>
        ))}
      </DropdownMenuSubContent>
    </DropdownMenuSub>
  );
};

export default DashboardWidgetMoveMenuItem;
