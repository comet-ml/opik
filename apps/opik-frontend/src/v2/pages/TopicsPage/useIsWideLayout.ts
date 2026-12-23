import { useCallback, useLayoutEffect, useState } from "react";
import { useObserveResizeNode } from "@/hooks/useObserveResizeNode";
import { WIDE_MIN_WIDTH } from "@/v2/pages/TopicsPage/constants";

// Undefined until the content is measured. Only the layout switch re-renders the page, not each resize step.
const useIsWideLayout = () => {
  const [isWide, setIsWide] = useState<boolean>();
  const measure = useCallback(
    (node: HTMLDivElement) => setIsWide(node.clientWidth >= WIDE_MIN_WIDTH),
    [],
  );
  const { ref, node } = useObserveResizeNode<HTMLDivElement>(measure);

  // The observer reports a frame late; measuring before paint keeps the narrow layout from flashing.
  useLayoutEffect(() => {
    if (node) measure(node);
  }, [node, measure]);

  return { ref, isWide };
};

export default useIsWideLayout;
