import React, { useState } from "react";
import { StringParam, useQueryParam } from "use-query-params";
import { TopicStats } from "@/types/topics";
import { cn } from "@/lib/utils";
import { PortalContainerProvider } from "@/lib/portal-container";
import { Sheet, SheetContent, SheetTopBar } from "@/ui/sheet";
import ResizableSidePanelArrowNavigation from "@/shared/ResizableSidePanel/ResizableSidePanelArrowNavigation";
import { useTraceLogsSidebarControls } from "@/v2/pages-shared/traces/TraceLogsSidebar/useTraceLogsSidebarControls";

type TopicPanelSheetProps = {
  // The map's topics, in its order: Previous and Next follow it.
  topics: TopicStats[];
  // The open topic; the sheet is closed without one.
  topic?: TopicStats;
  onSelect: (topicId: string) => void;
  onClose: () => void;
  renderPanel: (topic: TopicStats) => React.ReactNode;
};

// On a small screen the topic opens in a drawer from the right, over the map. J and K move to the previous and next
// topic; Esc and the close button close it. A sample trace opens on top of the drawer, and while it is open Esc
// and J/K go to the trace.
const TopicPanelSheet: React.FC<TopicPanelSheetProps> = ({
  topics,
  topic,
  onSelect,
  onClose,
  renderPanel,
}) => {
  // The closing sheet slides out with the last topic, not blank.
  const [shown, setShown] = useState(topic);
  if (topic && topic !== shown) setShown(topic);
  const index = topic ? topics.indexOf(topic) : -1;
  // The sample rows keep the open trace in this URL param (useTraceThreadPanelsState).
  const [traceId] = useQueryParam("trace", StringParam);
  const isTraceOpen = Boolean(traceId);
  // The logs panel opens over the drawer; J/K there must not switch the topic underneath.
  const { open: isLogsOpen } = useTraceLogsSidebarControls();
  // Portals from the drawer go into a full-screen layer inside it: the modal sheet blocks clicks and focus
  // outside its own DOM, and the trace panel must stack above it.
  const [layer, setLayer] = useState<HTMLDivElement | null>(null);

  return (
    <Sheet open={Boolean(topic)} onOpenChange={(open) => !open && onClose()}>
      <SheetContent
        className="flex w-[min(460px,92%)] flex-col gap-0 outline-none sm:max-w-none"
        aria-describedby={undefined}
        // Focus the drawer itself, not its first button: screen readers announce it, and Close shows no focus ring.
        onOpenAutoFocus={(event) => {
          event.preventDefault();
          (event.currentTarget as HTMLElement).focus();
        }}
        onEscapeKeyDown={(event) => isTraceOpen && event.preventDefault()}
        header={
          <SheetTopBar variant="info" title="Topic details">
            <ResizableSidePanelArrowNavigation
              horizontalNavigation={{
                hasPrevious: index > 0,
                hasNext: index >= 0 && index < topics.length - 1,
                onChange: (shift) => onSelect(topics[index + shift].id),
              }}
              showSeparator={false}
              ignoreHotkeys={isTraceOpen || isLogsOpen}
            />
          </SheetTopBar>
        }
      >
        <PortalContainerProvider value={layer}>
          <div className="min-h-0 flex-1 overflow-y-auto">
            {shown && renderPanel(shown)}
          </div>
        </PortalContainerProvider>
        <div
          ref={setLayer}
          className={cn("fixed inset-0", !isTraceOpen && "pointer-events-none")}
        />
      </SheetContent>
    </Sheet>
  );
};

export default TopicPanelSheet;
