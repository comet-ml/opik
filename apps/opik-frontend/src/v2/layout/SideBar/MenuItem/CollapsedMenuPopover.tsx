import React, { useEffect, useRef, useState } from "react";

import { Popover, PopoverAnchor, PopoverContent } from "@/ui/popover";
import { RouteSidebarPinned } from "@/types/sidebar";
import PinnedMenuSubItems from "@/v2/layout/SideBar/MenuItem/PinnedMenuSubItems";
import SidebarActionButton from "@/v2/layout/SideBar/MenuItem/SidebarActionButton";

const CLOSE_DELAY = 150;

type CollapsedMenuPopoverProps = {
  label: React.ReactNode;
  pinned?: RouteSidebarPinned;
  projectId?: string;
  action?: { label: string; openDialog: () => void };
  children: React.ReactElement;
};

const CollapsedMenuPopover: React.FC<CollapsedMenuPopoverProps> = ({
  label,
  pinned,
  projectId,
  action,
  children,
}) => {
  const [open, setOpen] = useState(false);
  const closeTimerRef = useRef<number | undefined>(undefined);
  const anchorRef = useRef<HTMLDivElement>(null);

  useEffect(() => () => window.clearTimeout(closeTimerRef.current), []);

  const show = () => {
    window.clearTimeout(closeTimerRef.current);
    setOpen(true);
  };

  const hideSoon = () => {
    window.clearTimeout(closeTimerRef.current);
    closeTimerRef.current = window.setTimeout(
      () => setOpen(false),
      CLOSE_DELAY,
    );
  };

  const hide = () => {
    window.clearTimeout(closeTimerRef.current);
    setOpen(false);
  };

  const hoverHandlers = {
    onMouseEnter: show,
    onMouseLeave: hideSoon,
    onFocus: show,
    onBlur: hideSoon,
  };

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverAnchor ref={anchorRef} asChild {...hoverHandlers}>
        {children}
      </PopoverAnchor>
      <PopoverContent
        side="right"
        align="start"
        className="max-h-[var(--radix-popover-content-available-height)] w-56 overflow-y-auto p-1"
        {...hoverHandlers}
        onOpenAutoFocus={(event) => event.preventDefault()}
        onInteractOutside={(event) => {
          if (anchorRef.current?.contains(event.target as Node)) {
            event.preventDefault();
          }
        }}
      >
        <div className="flex items-center justify-between gap-2 px-1.5 py-1">
          <span className="comet-body-xs-accented truncate text-light-slate">
            {label}
          </span>
          {action && (
            <SidebarActionButton
              label={action.label}
              onClick={() => {
                hide();
                action.openDialog();
              }}
            />
          )}
        </div>
        {pinned && (
          <PinnedMenuSubItems
            pinned={pinned}
            projectId={projectId}
            limit={false}
            onSelect={hide}
          />
        )}
      </PopoverContent>
    </Popover>
  );
};

export default CollapsedMenuPopover;
