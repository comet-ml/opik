import React, { useEffect, useRef } from "react";

import { formatDuration } from "@/lib/date";

const TICK_INTERVAL = 1000;

/** Whole seconds, floored at zero: a clock behind the server's must not show a negative duration. */
const elapsedSince = (startedAt: string): string | null => {
  const started = new Date(startedAt).getTime();
  if (isNaN(started)) return null;

  const elapsed = Math.floor(Math.max(0, Date.now() - started) / 1000) * 1000;
  return formatDuration(elapsed, false);
};

type TrainingElapsedProps = {
  startedAt?: string;
  className?: string;
};

/**
 * How long a run has been going, ticking on its own. The tick writes into the node rather than
 * through state: a per-tick re-render of a text node is what makes React throw under Google
 * Translate, which re-parents text nodes, and a duration has nothing to translate anyway.
 */
const TrainingElapsed: React.FunctionComponent<TrainingElapsedProps> = ({
  startedAt,
  className,
}) => {
  const nodeRef = useRef<HTMLSpanElement | null>(null);

  useEffect(() => {
    if (!startedAt) return;

    const write = () => {
      if (nodeRef.current) {
        nodeRef.current.textContent = elapsedSince(startedAt) ?? "";
      }
    };

    write();
    const interval = setInterval(write, TICK_INTERVAL);
    return () => clearInterval(interval);
  }, [startedAt]);

  if (!startedAt || elapsedSince(startedAt) === null) return null;

  return <span ref={nodeRef} className={className} translate="no" />;
};

export default TrainingElapsed;
