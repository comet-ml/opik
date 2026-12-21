import React, { useMemo, useState } from "react";
import uniqBy from "lodash/uniqBy";
import { UnifiedMediaItem } from "@/hooks/useUnifiedMedia";
import CollapsibleSection from "@/v2/pages-shared/traces/TraceDetailsPanel/CollapsibleSection";
import AttachmentThumbnail from "@/shared/attachments/AttachmentThumbnail/AttachmentThumbnail";
import AttachmentPreviewDialog from "@/shared/attachments/AttachmentPreviewDialog/AttachmentPreviewDialog";
import { ATTACHMENT_TYPE, AttachmentPreviewData } from "@/types/attachments";
import { ATTACHMENT_ORDER_MAP } from "@/constants/attachments";

type AttachmentsListProps = {
  media: UnifiedMediaItem[];
};

const AttachmentsList: React.FC<AttachmentsListProps> = ({ media }) => {
  const [previewData, setPreviewData] = useState<AttachmentPreviewData | null>(
    null,
  );

  // Deduplicate by URL and sort media by type for consistent display
  const previewDataArray = useMemo(() => {
    return uniqBy(media, "url")
      .map((item) => ({
        name: item.name,
        url: item.url,
        type: item.type,
        source: item.source,
      }))
      .sort(
        (a, b) => ATTACHMENT_ORDER_MAP[a.type] - ATTACHMENT_ORDER_MAP[b.type],
      );
  }, [media]);

  const hasAttachments = previewDataArray.length > 0;
  return hasAttachments ? (
    <CollapsibleSection
      title="Attachments"
      forceMount={false}
      bodyClassName="p-3"
    >
      <div className="flex flex-wrap gap-2">
        {previewDataArray.map((data) => (
          <AttachmentThumbnail
            key={data.url}
            previewData={data}
            onExpand={setPreviewData}
          />
        ))}
      </div>
      <AttachmentPreviewDialog
        open={Boolean(previewData)}
        setOpen={() => setPreviewData(null)}
        type={previewData?.type ?? ATTACHMENT_TYPE.IMAGE}
        name={previewData?.name ?? ""}
        url={previewData?.url ?? ""}
      ></AttachmentPreviewDialog>
    </CollapsibleSection>
  ) : null;
};

export default AttachmentsList;
