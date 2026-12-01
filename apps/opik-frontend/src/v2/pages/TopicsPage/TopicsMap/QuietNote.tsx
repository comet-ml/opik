import React from "react";
import { Info } from "lucide-react";
import { formatTopicDate } from "@/v2/pages/TopicsPage/helpers/format";

type QuietNoteProps = {
  since: string;
  days: number;
};

const QuietNote: React.FC<QuietNoteProps> = ({ since, days }) => (
  <div
    role="note"
    className="comet-body-xs flex items-start gap-2 rounded bg-warning-box-bg px-3 py-2 text-warning-box-text"
  >
    <Info className="mt-0.5 size-3.5 shrink-0" />
    <p>
      <span>{"No new traces since "}</span>
      <span className="comet-body-xs-accented">{formatTopicDate(since)}</span>
      <span>
        {` (${days} days ago). Topics still refresh every day from the traces left in the 30-day window, so they shrink as older days drop out. Weekly changes are hidden while the last 7 days are empty.`}
      </span>
    </p>
  </div>
);

export default QuietNote;
