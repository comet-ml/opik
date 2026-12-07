import React, { useEffect, useRef, useState } from "react";
import { Link, useMatchRoute } from "@tanstack/react-router";
import { ChevronDown } from "lucide-react";

import { cn } from "@/lib/utils";

const VISIBLE_COUNT = 3;

export type MenuSubItem = {
  id: string;
  label: string;
  path: string;
  params: Record<string, string>;
  search?: Record<string, string>;
};

type SidebarMenuSubItemsProps = {
  items: MenuSubItem[];
  limit?: boolean;
  guide?: boolean;
  onSelect?: () => void;
};

const SidebarMenuSubItems: React.FC<SidebarMenuSubItemsProps> = ({
  items,
  limit = true,
  guide = false,
  onSelect,
}) => {
  const [showAll, setShowAll] = useState(false);
  const listRef = useRef<HTMLUListElement>(null);
  const matchRoute = useMatchRoute();

  useEffect(() => {
    if (!showAll) return;

    const collapse = (event: MouseEvent) => {
      if (!listRef.current?.contains(event.target as Node)) {
        setShowAll(false);
      }
    };
    document.addEventListener("mousedown", collapse);
    return () => document.removeEventListener("mousedown", collapse);
  }, [showAll]);

  const hasMore = limit && items.length > VISIBLE_COUNT;
  const visibleItems =
    hasMore && !showAll
      ? items.filter(
          (item, index) =>
            index < VISIBLE_COUNT ||
            matchRoute({
              to: item.path,
              params: item.params,
              search: item.search,
              fuzzy: true,
            }),
        )
      : items;

  const list = (
    <ul ref={listRef} className="flex min-w-0 flex-1 flex-col">
      {visibleItems.map((subItem) => (
        <li key={subItem.id} className="flex">
          <Link
            to={subItem.path}
            params={subItem.params}
            search={subItem.search}
            activeOptions={{ exact: false }}
            onClick={onSelect}
            className="comet-body-xs flex h-6 w-full min-w-0 items-center rounded-md px-1.5 text-foreground hover:bg-primary-foreground data-[status=active]:bg-primary-100 data-[status=active]:text-primary"
          >
            <span className="truncate">{subItem.label}</span>
          </Link>
        </li>
      ))}
      {hasMore && (
        <li className="flex">
          <button
            type="button"
            className="comet-body-xs flex h-6 w-full items-center gap-1 rounded-md px-1.5 text-foreground hover:bg-primary-foreground"
            onClick={() => setShowAll((value) => !value)}
          >
            <span>{showAll ? "Show less" : `Show all ${items.length}`}</span>
            <ChevronDown
              className={cn("size-3 shrink-0", showAll && "rotate-180")}
            />
          </button>
        </li>
      )}
    </ul>
  );

  if (!guide) return list;

  return (
    <div className="flex pl-1.5 pt-1">
      <div className="flex w-3.5 shrink-0 justify-center pb-1">
        <div className="w-px bg-border" />
      </div>
      {list}
    </div>
  );
};

export default SidebarMenuSubItems;
