export enum ATTACHMENT_TYPE {
  IMAGE = "image",
  VIDEO = "video",
  AUDIO = "audio",
  PDF = "pdf",
  TEXT = "text",
  OTHER = "other",
}

export type AttachmentEntityType = "span" | "trace";

export interface Attachment {
  link: string;
  file_name: string;
  file_size: number;
  mime_type: string;
}

export interface AttachmentWithType extends Attachment {
  type: ATTACHMENT_TYPE;
}

export type ParsedImageData = {
  url: string;
  name: string;
  /**
   * True if this media was replaced with a placeholder in the transformed JSON.
   * Used to determine if a placeholder field should be assigned in UnifiedMediaItem.
   */
  hasPlaceholder?: boolean;
};

export type AttachmentPreviewData = {
  type: ATTACHMENT_TYPE;
  name: string;
  url: string;
  /**
   * "attachment" when the URL was issued by the Opik attachments API, which makes it
   * trusted whatever object storage host it points to. Absent or "inline" for URLs
   * found in user data.
   */
  source?: "inline" | "attachment";
};

export type ParsedVideoData = {
  url: string;
  name: string;
  /**
   * Optional mime type hint for rendering (e.g. video/mp4).
   * When provided, consumers can display or transform the video appropriately.
   */
  mimeType?: string;
  /**
   * True if this media was replaced with a placeholder in the transformed JSON.
   * Used to determine if a placeholder field should be assigned in UnifiedMediaItem.
   */
  hasPlaceholder?: boolean;
};

export type ParsedAudioData = {
  url: string;
  name: string;
  /**
   * Optional mime type hint for rendering (e.g. audio/mpeg).
   * When provided, consumers can display or transform the audio appropriately.
   */
  mimeType?: string;
  /**
   * True if this media was replaced with a placeholder in the transformed JSON.
   * Used to determine if a placeholder field should be assigned in UnifiedMediaItem.
   */
  hasPlaceholder?: boolean;
};

export type ParsedPdfData = {
  url: string;
  name: string;
  hasPlaceholder?: boolean;
};

export type ParsedMediaData =
  | (ParsedImageData & { type: ATTACHMENT_TYPE.IMAGE })
  | (ParsedVideoData & { type: ATTACHMENT_TYPE.VIDEO })
  | (ParsedAudioData & { type: ATTACHMENT_TYPE.AUDIO })
  | (ParsedPdfData & { type: ATTACHMENT_TYPE.PDF });
