import React, { useCallback, useMemo, useState } from "react";
import { Skeleton } from "@/ui/skeleton";
import { useObserveResizeNode } from "@/hooks/useObserveResizeNode";
import {
  CELL_CONTENT,
  getCellContent,
} from "@/v2/pages/TopicsPage/helpers/cellContent";
import { treemapLayout } from "@/v2/pages/TopicsPage/helpers/treemapLayout";
import {
  MAP_GAP,
  MIN_CELL_AREA,
} from "@/v2/pages/TopicsPage/TopicsMap/constants";

// Ten made-up weights, laid out as the map lays out real topics.
const TILE_WEIGHTS = [30, 18, 14, 10, 8, 6, 5, 4, 3, 2];

// The map's tiles with a badge and, where they fit, name and share lines.
const TopicsMapSkeleton: React.FC<{ height: number }> = ({ height }) => {
  const [width, setWidth] = useState(0);
  const { ref } = useObserveResizeNode<HTMLDivElement>(
    useCallback((node) => setWidth(node.clientWidth), []),
  );
  const rects = useMemo(
    () =>
      treemapLayout(TILE_WEIGHTS, {
        width,
        height,
        gap: MAP_GAP,
        minArea: MIN_CELL_AREA,
      }),
    [width, height],
  );

  return (
    <div className="flex min-w-0 flex-col gap-1.5 rounded-md border px-4 py-3">
      <div className="flex h-6 items-center">
        <Skeleton className="h-[18px] w-28" />
      </div>
      <div ref={ref} className="relative w-full" style={{ height }}>
        {rects.map((rect, i) => (
          <div
            key={i}
            aria-hidden
            className="absolute flex flex-col gap-1.5 rounded border border-border p-2"
            style={{
              left: rect.x,
              top: rect.y,
              width: rect.width,
              height: rect.height,
            }}
          >
            <Skeleton className="size-4" />
            {getCellContent(rect) === CELL_CONTENT.full && (
              <>
                <Skeleton
                  className="h-3"
                  style={{ width: `${Math.min(60, 40 + i * 4)}%` }}
                />
                <Skeleton
                  className="h-2.5"
                  style={{ width: `${Math.min(80, 55 + i * 3)}%` }}
                />
              </>
            )}
          </div>
        ))}
      </div>
    </div>
  );
};

export default TopicsMapSkeleton;
