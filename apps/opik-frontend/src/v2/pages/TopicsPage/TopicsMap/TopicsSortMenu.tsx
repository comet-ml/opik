import React from "react";
import { ChevronDown } from "lucide-react";
import { Button } from "@/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuRadioGroup,
  DropdownMenuRadioItem,
  DropdownMenuTrigger,
} from "@/ui/dropdown-menu";
import { SORT_LABELS, TOPICS_SORT } from "@/v2/pages/TopicsPage/constants";

type TopicsSortMenuProps = {
  sort: TOPICS_SORT;
  onSortChange: (sort: TOPICS_SORT) => void;
};

const TopicsSortMenu: React.FC<TopicsSortMenuProps> = ({
  sort,
  onSortChange,
}) => {
  const triggerLabel = `By ${SORT_LABELS[sort].toLowerCase()}`;

  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button
          variant="ghost"
          size="2xs"
          className="gap-0.5 px-0 text-foreground"
          aria-label={`Sort topics: ${triggerLabel}`}
        >
          <span>{triggerLabel}</span>
          <ChevronDown className="size-3" />
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="w-40 p-1.5">
        <DropdownMenuRadioGroup
          value={sort}
          onValueChange={(value) => onSortChange(value as TOPICS_SORT)}
        >
          {Object.values(TOPICS_SORT).map((value) => (
            <DropdownMenuRadioItem
              key={value}
              value={value}
              className="comet-body-xs h-6 rounded p-1 focus-visible:ring-1 focus-visible:ring-inset focus-visible:ring-ring data-[state=checked]:bg-primary-100 data-[state=checked]:text-primary [&>span:first-child]:hidden"
            >
              {SORT_LABELS[value]}
            </DropdownMenuRadioItem>
          ))}
        </DropdownMenuRadioGroup>
      </DropdownMenuContent>
    </DropdownMenu>
  );
};

export default TopicsSortMenu;
