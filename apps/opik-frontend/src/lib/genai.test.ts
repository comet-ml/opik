import { describe, expect, it } from "vitest";
import { getGenAIPartsPreview } from "@/lib/genai";

describe("getGenAIPartsPreview", () => {
  it("previews a transcription when there is no text or reasoning part", () => {
    expect(
      getGenAIPartsPreview([
        { type: "blob", modality: "audio", content: "UklGRg==" },
        { type: "transcription", content: "It is sunny" },
      ]),
    ).toBe("It is sunny");
  });

  it("previews a compaction when there is no text, reasoning or transcription part", () => {
    expect(
      getGenAIPartsPreview([
        {
          type: "compaction",
          id: "cmp_1",
          content: "Earlier turns, summarised",
        },
      ]),
    ).toBe("Earlier turns, summarised");
  });

  it("labels an undocumented part with its original type", () => {
    expect(
      getGenAIPartsPreview([
        { type: "_OTHER", type_original: "search_result" },
      ]),
    ).toBe("[search_result]");
  });

  it("labels a server tool call with its name", () => {
    expect(
      getGenAIPartsPreview([
        { type: "server_tool_call", id: "srv_1", name: "web_search" },
      ]),
    ).toBe("Server tool call: web_search");
  });
});
