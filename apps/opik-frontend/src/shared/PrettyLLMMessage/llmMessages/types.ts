import { ComponentType } from "react";
import {
  PrettyLLMMessageTextBlockProps,
  PrettyLLMMessageImageBlockProps,
  PrettyLLMMessageVideoBlockProps,
  PrettyLLMMessageAudioPlayerBlockProps,
  PrettyLLMMessageCodeBlockProps,
  PrettyLLMMessageUsageProps,
  MessageRole,
} from "@/shared/PrettyLLMMessage/types";

// Format types
export type LLMMessageFormat =
  | "openai"
  | "langchain"
  | "anthropic"
  | "google"
  | "playground";

// Detection result
export interface LLMMessageFormatDetectionResult {
  supported: boolean;
  empty?: boolean;
  format?: LLMMessageFormat;
  confidence?: "high" | "medium" | "low";
}

// Block descriptor with component reference (Component-as-Data pattern)
export type LLMBlockDescriptor =
  | {
      blockType: "text";
      component: ComponentType<PrettyLLMMessageTextBlockProps>;
      props: PrettyLLMMessageTextBlockProps;
    }
  | {
      blockType: "image";
      component: ComponentType<PrettyLLMMessageImageBlockProps>;
      props: PrettyLLMMessageImageBlockProps;
    }
  | {
      blockType: "video";
      component: ComponentType<PrettyLLMMessageVideoBlockProps>;
      props: PrettyLLMMessageVideoBlockProps;
    }
  | {
      blockType: "audio";
      component: ComponentType<PrettyLLMMessageAudioPlayerBlockProps>;
      props: PrettyLLMMessageAudioPlayerBlockProps;
    }
  | {
      blockType: "code";
      component: ComponentType<PrettyLLMMessageCodeBlockProps>;
      props: PrettyLLMMessageCodeBlockProps;
    };

// Message descriptor
export interface LLMMessageDescriptor {
  id: string;
  role: MessageRole;
  label?: string;
  blocks: LLMBlockDescriptor[];
  finishReason?: string;
  contentFingerprint?: string;
}

// Mapper result with messages and shared usage
export interface LLMMapperResult {
  messages: LLMMessageDescriptor[];
  usage?: PrettyLLMMessageUsageProps["usage"];
}

// Detector configuration. `formatHint` is set when the span's provider points
// to this format, so a detector can accept a shape that is too generic to
// claim on its own.
export interface FormatDetectorConfig {
  fieldType?: "input" | "output";
  formatHint?: LLMMessageFormat;
}

// Format detector contract
export type FormatDetector = (
  data: unknown,
  prettifyConfig?: FormatDetectorConfig,
) => boolean;

// Format mapper contract
export type FormatMapper = (
  data: unknown,
  prettifyConfig?: { fieldType?: "input" | "output" },
) => LLMMapperResult;

// Format combiner contract
export type FormatCombiner = (
  input: { raw: unknown; mapped: LLMMapperResult },
  output: { raw: unknown; mapped: LLMMapperResult },
) => LLMMapperResult;

// Format interface
export interface LLMMessageFormatImplementation {
  name: LLMMessageFormat;
  detector: FormatDetector;
  mapper: FormatMapper;
  combiner?: FormatCombiner;
}
