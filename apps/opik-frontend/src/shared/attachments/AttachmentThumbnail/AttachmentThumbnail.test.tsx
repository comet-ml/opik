import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";

import { processInputData } from "@/lib/images";
import { ATTACHMENT_TYPE } from "@/types/attachments";
import { TooltipProvider } from "@/ui/tooltip";
import AttachmentThumbnail from "./AttachmentThumbnail";

const renderPdf = (url: string) => {
  const { media } = processInputData({ document: url });
  expect(media).toHaveLength(1);
  const [pdf] = media;
  expect(pdf).toMatchObject({ type: ATTACHMENT_TYPE.PDF, url });
  const onExpand = vi.fn();
  render(<AttachmentThumbnail previewData={pdf} onExpand={onExpand} />, {
    wrapper: TooltipProvider,
  });
  return { pdf, onExpand };
};

describe("PDF thumbnails for dataset values", () => {
  it.each([
    `${window.location.origin}/files/report.pdf`,
    "https://bucket.s3.amazonaws.com/opik/attachment/report.pdf",
  ])("opens the preview for %s", (url) => {
    const { pdf, onExpand } = renderPdf(url);
    fireEvent.click(screen.getByRole("button", { name: "Open in fullscreen" }));
    expect(onExpand).toHaveBeenCalledWith(pdf);
  });

  it.each([
    "https://external.example/report.pdf",
    "data:application/pdf;base64,JVBERi0xLjQ=",
  ])("offers the original file without opening a preview for %s", (url) => {
    const { pdf, onExpand } = renderPdf(url);
    expect(
      screen.queryByRole("button", { name: "Open in fullscreen" }),
    ).toBeNull();
    fireEvent.click(screen.getByText(pdf.name));
    expect(onExpand).not.toHaveBeenCalled();
    expect(screen.getByRole("link")).toHaveAttribute("href", url);
  });
});

describe("thumbnails for links from the attachments API", () => {
  const url =
    "https://storage.googleapis.com/bucket/opik/attachment/report.pdf?X-Amz-Expires=3600";

  const renderAttachment = (
    type: ATTACHMENT_TYPE,
    source?: "inline" | "attachment",
  ) => {
    const previewData = { type, name: "report", url, source };
    const onExpand = vi.fn();
    render(
      <AttachmentThumbnail previewData={previewData} onExpand={onExpand} />,
      { wrapper: TooltipProvider },
    );
    return { previewData, onExpand };
  };

  it.each([ATTACHMENT_TYPE.PDF, ATTACHMENT_TYPE.TEXT])(
    "opens the %s preview on a storage host that is not AWS",
    (type) => {
      const { previewData, onExpand } = renderAttachment(type, "attachment");
      fireEvent.click(
        screen.getByRole("button", { name: "Open in fullscreen" }),
      );
      expect(onExpand).toHaveBeenCalledWith(previewData);
    },
  );

  it.each([undefined, "inline" as const])(
    "does not open a preview for the same URL when its source is %s",
    (source) => {
      const { onExpand } = renderAttachment(ATTACHMENT_TYPE.PDF, source);
      expect(
        screen.queryByRole("button", { name: "Open in fullscreen" }),
      ).toBeNull();
      expect(onExpand).not.toHaveBeenCalled();
    },
  );
});
