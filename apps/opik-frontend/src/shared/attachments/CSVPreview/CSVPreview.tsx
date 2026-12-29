import React, { useRef } from "react";
import { useQuery } from "@tanstack/react-query";
import { useVirtualizer } from "@tanstack/react-virtual";

import { readCsv } from "@/lib/model-prices/csvUpload";
import { formatFileSize } from "@/lib/file";
import Loader from "@/shared/Loader/Loader";
import NoData from "@/shared/NoData/NoData";

const MAX_PREVIEW_SIZE = 5 * 1024 * 1024;
const ROW_HEIGHT = 36;
const COLUMN_WIDTH = 180;
const OVERSCAN_ROWS = 10;

type CSVData = {
  header: string[];
  rows: string[][];
};

// Reads in chunks so that a huge file is abandoned at the limit instead of being downloaded in full.
const fetchCsvText = async (url: string, signal: AbortSignal) => {
  const response = await fetch(url, { signal });
  if (!response.ok) {
    throw new Error(`Failed to load the CSV file (${response.status}).`);
  }

  if (!response.body) return "";

  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let text = "";
  let size = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) return text + decoder.decode();
    size += value.length;
    if (size > MAX_PREVIEW_SIZE) {
      await reader.cancel();
      throw new Error(
        `This file is larger than ${formatFileSize(
          MAX_PREVIEW_SIZE,
        )}. Download it to see its content.`,
      );
    }
    text += decoder.decode(value, { stream: true });
  }
};

const parseCsv = (text: string): CSVData => {
  const { records, isClosed } = readCsv(text);
  if (!isClosed) {
    throw new Error(
      "This isn't valid CSV. A quote is opened but never closed.",
    );
  }
  if (!records.length) throw new Error("CSV file is empty");

  // Rows can be longer than the header, and their extra values should still be visible.
  const columnCount = records.reduce(
    (max, { values }) => Math.max(max, values.length),
    0,
  );
  const [header, ...rows] = records.map(({ values }) =>
    Array.from({ length: columnCount }, (_, i) => values[i] ?? ""),
  );
  return { header, rows };
};

const CSVTable: React.FC<CSVData> = ({ header, rows }) => {
  const scrollRef = useRef<HTMLDivElement>(null);
  const virtualizer = useVirtualizer({
    count: rows.length,
    getScrollElement: () => scrollRef.current,
    estimateSize: () => ROW_HEIGHT,
    overscan: OVERSCAN_ROWS,
  });
  const virtualRows = virtualizer.getVirtualItems();
  const paddingTop = virtualRows[0]?.start ?? 0;
  const paddingBottom =
    virtualizer.getTotalSize() -
    (virtualRows[virtualRows.length - 1]?.end ?? 0);

  return (
    <div ref={scrollRef} className="size-full overflow-auto rounded-md border">
      <table
        className="w-full table-fixed border-separate border-spacing-0 text-left"
        style={{ minWidth: header.length * COLUMN_WIDTH }}
        aria-rowcount={rows.length + 1}
      >
        <thead className="sticky top-0 z-10 bg-primary-foreground">
          <tr style={{ height: ROW_HEIGHT }}>
            {header.map((name, i) => (
              <th
                key={i}
                title={name}
                className="comet-body-s-accented truncate border-b border-r px-3 last:border-r-0"
              >
                {name}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {paddingTop > 0 && <tr style={{ height: paddingTop }} />}
          {virtualRows.map(({ index }) => (
            <tr
              key={index}
              aria-rowindex={index + 2}
              style={{ height: ROW_HEIGHT }}
            >
              {rows[index].map((value, i) => (
                <td
                  key={i}
                  title={value}
                  className="comet-body-s truncate border-b border-r px-3 last:border-r-0"
                >
                  {value}
                </td>
              ))}
            </tr>
          ))}
          {paddingBottom > 0 && <tr style={{ height: paddingBottom }} />}
        </tbody>
      </table>
    </div>
  );
};

interface CSVPreviewProps {
  url: string;
}

const CSVPreview: React.FC<CSVPreviewProps> = ({ url }) => {
  const { data, isPending, isError, error } = useQuery({
    queryKey: ["csv", url],
    queryFn: async ({ signal }) => parseCsv(await fetchCsvText(url, signal)),
    retry: false,
  });

  if (isPending) return <Loader />;

  if (isError) return <NoData icon={null} message={error.message} />;

  return <CSVTable header={data.header} rows={data.rows} />;
};

export default CSVPreview;
