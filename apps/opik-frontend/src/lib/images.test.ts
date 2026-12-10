import { describe, it, expect, vi, beforeEach } from "vitest";
import * as utils from "@/lib/utils";
import {
  detectBase64MimeType,
  extractWrappedAttachmentPlaceholder,
  isBackendAttachmentPlaceholder,
  isImageBase64String,
  isImageContent,
  parseAudioValue,
  parseImageValue,
  parsePdfValue,
  parseVideoValue,
  processInputData,
  processInputDataInternal,
} from "@/lib/images";
import { ATTACHMENT_TYPE } from "@/types/attachments";

// Mock dependencies
vi.mock("@/lib/utils", () => ({
  safelyParseJSON: vi.fn((input) => {
    try {
      return JSON.parse(input);
    } catch (e) {
      return undefined;
    }
  }),
}));

describe("processInputData", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it("should return empty result when input is undefined", () => {
    const result = processInputData(undefined);
    expect(result).toEqual({
      media: [],
      formattedData: undefined,
    });
  });

  it("should return empty images array when input has no images", () => {
    const input = { text: "Hello world" };
    const result = processInputData(input);
    expect(result.media).toEqual([]);
    expect(result.formattedData).toEqual(input);
  });

  it("extracts PDF URLs and replaces inline PDFs with numbered placeholders", () => {
    const url = "https://example.com/report.png.PDF?version=2#page=1";
    const inline = "data:application/pdf;base64,JVBERi0xLjc=";
    const result = processInputData({ documents: [url, inline, inline] });

    expect(result.media).toEqual([
      {
        url: inline,
        name: "Base64 PDF: [pdf_0]",
        type: ATTACHMENT_TYPE.PDF,
        hasPlaceholder: true,
      },
      { url, name: "report.png.PDF", type: ATTACHMENT_TYPE.PDF },
    ]);
    expect(result.formattedData).toEqual({
      documents: [url, "[pdf_0]", "[pdf_1]"],
    });
  });

  it("keeps a PDF file in a message out of the audio and video lists", () => {
    const url = "https://example.com/report.pdf";
    const content = [{ type: "file", file: { file_id: url } }];
    expect(processInputData({ messages: [{ content }] }).media).toEqual([
      { url, name: "report.pdf", type: ATTACHMENT_TYPE.PDF },
    ]);
  });

  it("turns a base64 PDF in a message file part into one PDF", () => {
    const url = "data:application/pdf;base64,JVBERi0xLjcKJcfsj6IKMSAwIG9iago=";
    const content = [
      { type: "text", text: "Summarize this file" },
      { type: "file", file: { filename: "report.pdf", file_data: url } },
    ];
    const expected = {
      media: [
        {
          url,
          name: "Base64 PDF: [pdf_0]",
          type: ATTACHMENT_TYPE.PDF,
          hasPlaceholder: true,
        },
      ],
      formattedData: {
        messages: [
          {
            content: [
              content[0],
              {
                type: "file",
                file: { filename: "report.pdf", file_data: "[pdf_0]" },
              },
            ],
          },
        ],
      },
    };
    const input = { messages: [{ content }] };
    expect(processInputDataInternal(input)).toEqual(expected);
    expect(processInputData(input)).toEqual(expected);
  });

  it("recognizes PDF data URIs with MIME parameters", () => {
    const url = "data:application/pdf;name=x.pdf;charset=utf-8;base64,JVBERg==";
    expect(parsePdfValue(url)).toEqual({ url, name: "Base64 PDF" });
    const result = processInputDataInternal({ document: url });
    expect(result.media).toEqual([
      {
        url,
        name: "Base64 PDF: [pdf_0]",
        type: ATTACHMENT_TYPE.PDF,
        hasPlaceholder: true,
      },
    ]);
    expect(result.formattedData).toEqual({ document: "[pdf_0]" });
  });

  it.each([".", ")", "!", ",", ";", ":"])(
    "extracts a PDF URL before trailing %s in prose",
    (punctuation) => {
      const url = "https://example.com/report.pdf";
      const input = { text: `Read ${url}${punctuation} Then continue.` };
      expect(processInputData(input)).toEqual({
        media: [{ url, name: "report.pdf", type: ATTACHMENT_TYPE.PDF }],
        formattedData: input,
      });
    },
  );

  it.each(["video_url", "audio_url"])("keeps only the PDF from %s", (type) => {
    const url = "https://example.com/report.pdf";
    const input = { messages: [{ content: [{ type, [type]: { url } }] }] };
    const expected = [{ url, name: "report.pdf", type: ATTACHMENT_TYPE.PDF }];
    expect(processInputDataInternal(input).media).toEqual(expected);
    expect(processInputData(input).media).toEqual(expected);
  });

  it("only recognizes a PDF extension in the URL path", () => {
    const values = [
      "https://example.com/a.pdf.txt",
      "https://example.com/a.pdfx",
      "https://example.com/?q=a.pdf",
    ];
    expect(processInputData({ values }).media).toEqual([]);
  });

  it("should extract OpenAI image URLs from messages", () => {
    const input = {
      messages: [
        {
          content: [
            { type: "text", text: "Hello" },
            {
              type: "image_url",
              image_url: { url: "https://example.com/image.jpg" },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0]).toEqual({
      url: "https://example.com/image.jpg",
      name: "image.jpg",
      type: ATTACHMENT_TYPE.IMAGE,
    });
  });

  it("should extract data URI images", () => {
    const dataURI = "data:image/png;base64,iVBORw0KGgo";
    const input = { text: `Check this image: ${dataURI}` };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe(dataURI);
    expect(result.media[0].name).toBe("Base64: [image_0]");
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.IMAGE);
    expect(result.formattedData).toEqual({
      text: "Check this image: [image_0]",
    });
  });

  it("should extract prefixed base64 images", () => {
    const base64Image = "iVBORw0KGgoAAAA"; // PNG prefix
    const input = { text: `Raw base64: ${base64Image}` };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe(`data:image/png;base64,${base64Image}`);
    expect(result.media[0].name).toBe("Base64: [image_0]");
  });

  it("should extract image URLs from text", () => {
    const input = {
      text: 'Images: "https://example.com/image1.jpg" and "https://example.com/image2.png?size=large"',
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(2);
    expect(result.media[0].url).toBe("https://example.com/image1.jpg");
    expect(result.media[1].url).toBe(
      "https://example.com/image2.png?size=large",
    );
  });

  it("should deduplicate images with the same URL", () => {
    const input = {
      messages: [
        {
          content: [
            {
              type: "image_url",
              image_url: { url: "https://example.com/image.jpg" },
            },
            {
              type: "image_url",
              image_url: { url: "https://example.com/image.jpg" }, // Duplicate URL
            },
          ],
        },
      ],
      text: 'Look at "https://example.com/image.jpg"', // Same URL again
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe("https://example.com/image.jpg");
  });

  it("should handle multiple types of images in one input", () => {
    const dataURI = "data:image/jpeg;base64,/9j/";
    const base64Image = "iVBORw0KGgoAAAA"; // PNG prefix

    const input = {
      messages: [
        {
          content: [
            { type: "text", text: "Hello" },
            {
              type: "image_url",
              image_url: { url: "https://example.com/photo.jpg" },
            },
          ],
        },
      ],
      text: `Image1: ${dataURI}, Image2: ${base64Image}, URL: "https://images.com/pic.png"`,
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(4);

    // Check that we have one of each type
    expect(
      result.media.some((img) => img.url === "https://example.com/photo.jpg"),
    ).toBeTruthy();
    expect(result.media.some((img) => img.url === dataURI)).toBeTruthy();
    expect(
      result.media.some((img) =>
        img.url.includes("data:image/png;base64,iVBORw0KGgoAAAA"),
      ),
    ).toBeTruthy();
    expect(
      result.media.some((img) => img.url === "https://images.com/pic.png"),
    ).toBeTruthy();
  });

  it("should skip non-image OpenAI content", () => {
    const input = {
      messages: [
        {
          content: [
            { type: "text", text: "Just text" },
            { type: "other_type", data: "Not an image" },
          ],
        },
      ],
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(0);
  });

  it("should handle malformed image_url content", () => {
    const input = {
      messages: [
        {
          content: [
            { type: "image_url", image_url: {} }, // Missing URL
            { type: "image_url" }, // Missing image_url object
            { type: "image_url", image_url: { url: 123 } }, // URL is not a string
          ],
        },
      ],
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(0);
  });

  it("should properly extract images with URL parameters and fragments", () => {
    const input = {
      text: 'Check "https://example.com/image.jpg?width=800&height=600#section1"',
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe(
      "https://example.com/image.jpg?width=800&height=600#section1",
    );
    expect(result.media[0].name).toBe("image.jpg");
  });

  it("should extract image names correctly from URLs", () => {
    const input = {
      messages: [
        {
          content: [
            {
              type: "image_url",
              image_url: {
                url: "https://example.com/path/to/my-awesome-image.jpg",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].name).toBe("my-awesome-image.jpg");
  });

  it("should handle base64 images with different prefixes", () => {
    // Test different prefixes from BASE64_PREFIXES_MAP

    const prefixes = {
      "/9j/4AAQSkZJRgABAQAAAQABAAD/": "jpeg", // minimal JPEG
      "R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7": "gif", // minimal GIF
      "Qk1GAwAAAAgAAAA//8AAwAAA": "bmp", // minimal BMP
      "SUkqAGkAAAD/AAEAAAABAAEAAAABAAEAAAD/": "tiff", // minimal TIFF
      UklGRgAAAABXRUJQVlA4: "webp", // minimal WebP (RIFF + WEBP header)
    };

    for (const [prefix, format] of Object.entries(prefixes)) {
      const input = { text: `Image: ${prefix}` };
      const result = processInputData(input);

      expect(result.media).toHaveLength(1);
      expect(result.media[0].url).toBe(`data:image/${format};base64,${prefix}`);
      expect(result.media[0].name).toMatch(/Base64: \[image_\d+\]/);
    }
  });

  it("should handle image URLs with all supported extensions", () => {
    // Sample of supported extensions from IMAGE_URL_EXTENSIONS
    const extensions = ["jpg", "png", "gif", "webp", "svg", "avif", "heic"];

    const urls = extensions.map((ext) => `"https://example.com/image.${ext}"`);
    const input = { text: `Images: ${urls.join(" ")}` };

    const result = processInputData(input);

    expect(result.media).toHaveLength(extensions.length);

    extensions.forEach((ext, idx) => {
      expect(result.media[idx].url).toBe(`https://example.com/image.${ext}`);
      expect(result.media[idx].name).toBe(`image.${ext}`);
    });
  });

  it("should call safelyParseJSON with updated input string", () => {
    const dataURI = "data:image/png;base64,iVBORw0KGgo...";
    const input = { text: `Image: ${dataURI}` };

    processInputData(input);

    expect(utils.safelyParseJSON).toHaveBeenCalled();
    // The input to safelyParseJSON should have the image replaced with [image_0]
    const parsedArg = vi.mocked(utils.safelyParseJSON).mock.calls[0][0];
    expect(parsedArg).toContain("[image_0]");
    expect(parsedArg).not.toContain(dataURI);
  });

  it("should handle empty messages array", () => {
    const input = { messages: [] };
    const result = processInputData(input);
    expect(result.media).toHaveLength(0);
  });

  it("should handle null or undefined content in messages", () => {
    const input = {
      messages: [
        { content: null },
        { content: undefined },
        {}, // No content property
      ],
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(0);
  });
});

// Helper function tests
describe("Helper functions", () => {
  it("isImageContent should validate image content correctly", () => {
    expect(
      isImageContent({
        type: "image_url",
        image_url: { url: "https://example.com/img.jpg" },
      }),
    ).toBe(true);
    expect(isImageContent({ type: "image_url", image_url: {} } as never)).toBe(
      false,
    );
    expect(isImageContent({ type: "image_url" })).toBe(false);
    expect(
      isImageContent({ type: "text", text: "Not an image" } as never),
    ).toBe(false);
    expect(isImageContent(undefined)).toBe(false);
    expect(isImageContent(null as never)).toBe(false);
  });

  it("isImageBase64String should identify base64 images correctly", () => {
    expect(isImageBase64String("data:image/png;base64,abc")).toBe(true);
    expect(isImageBase64String("iVBORw0KGgo")).toBe(true); // PNG prefix
    expect(isImageBase64String("/9j/abc")).toBe(true); // JPEG prefix
    expect(isImageBase64String("R0lGODlh")).toBe(true); // GIF prefix
    expect(isImageBase64String("Not a base64 image")).toBe(false);
    expect(isImageBase64String("")).toBe(false);
    expect(isImageBase64String(undefined)).toBe(false);
    expect(isImageBase64String(123)).toBe(false);
  });
});

describe("Duplicate media detection", () => {
  it("should skip video URL in image_url field", () => {
    const input = {
      messages: [
        {
          content: [
            {
              type: "image_url",
              image_url: {
                url: "https://cdn.pixabay.com/video/2024/01/15/video.mp4",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);

    // Video URL should be extracted as video (not image)
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe(
      "https://cdn.pixabay.com/video/2024/01/15/video.mp4",
    );
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.VIDEO);
  });

  it("should skip image URL in video_url field", () => {
    const input = {
      messages: [
        {
          content: [
            {
              type: "video_url",
              video_url: {
                url: "https://example.com/image.jpg",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);

    // Image URL should be extracted as image (not video)
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe("https://example.com/image.jpg");
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.IMAGE);
  });

  it("should keep extensionless URLs in image_url as images", () => {
    const input = {
      messages: [
        {
          content: [
            {
              type: "image_url",
              image_url: {
                url: "https://api.example.com/media/12345",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);

    // Extensionless URL should be kept as image based on field type
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe("https://api.example.com/media/12345");
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.IMAGE);
  });

  it("should keep extensionless URLs in video_url as videos", () => {
    const input = {
      messages: [
        {
          content: [
            {
              type: "video_url",
              video_url: {
                url: "https://api.example.com/media/12345",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);

    // Extensionless URL should be kept as video based on field type
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe("https://api.example.com/media/12345");
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.VIDEO);
  });

  it("should handle mix of correct and incorrect extension types", () => {
    const input = {
      messages: [
        {
          content: [
            {
              type: "image_url",
              image_url: { url: "https://example.com/photo.jpg" }, // correct
            },
            {
              type: "image_url",
              image_url: { url: "https://example.com/video.mp4" }, // wrong ext
            },
            {
              type: "video_url",
              video_url: { url: "https://example.com/clip.webm" }, // correct
            },
            {
              type: "video_url",
              video_url: { url: "https://example.com/image.png" }, // wrong ext
            },
          ],
        },
      ],
    };

    const result = processInputData(input);

    // All 4 items should be extracted with their correct types
    expect(result.media).toHaveLength(4);

    const images = result.media.filter((m) => m.type === ATTACHMENT_TYPE.IMAGE);
    const videos = result.media.filter((m) => m.type === ATTACHMENT_TYPE.VIDEO);

    expect(images).toHaveLength(2);
    expect(images.some((m) => m.url === "https://example.com/photo.jpg")).toBe(
      true,
    );
    expect(images.some((m) => m.url === "https://example.com/image.png")).toBe(
      true,
    );

    expect(videos).toHaveLength(2);
    expect(videos.some((m) => m.url === "https://example.com/clip.webm")).toBe(
      true,
    );
    expect(videos.some((m) => m.url === "https://example.com/video.mp4")).toBe(
      true,
    );
  });

  it("should remove cross-duplicates and prioritize video type", () => {
    const input = {
      messages: [
        {
          content: [
            {
              type: "image_url",
              image_url: { url: "https://example.com/media.mp4" },
            },
          ],
        },
      ],
      text: 'Check this video: "https://example.com/media.mp4"',
    };

    const result = processInputData(input);

    // URL with .mp4 should be deduplicated and appear as video
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe("https://example.com/media.mp4");
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.VIDEO);
  });

  it("should handle video URLs with query parameters in image_url field", () => {
    const input = {
      messages: [
        {
          content: [
            {
              type: "image_url",
              image_url: {
                url: "https://cdn.example.com/video.mp4?quality=high&size=large",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);

    // Video URL with query params should be extracted as video
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe(
      "https://cdn.example.com/video.mp4?quality=high&size=large",
    );
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.VIDEO);
  });

  it("should handle base64 videos correctly in video_url field", () => {
    const base64Video = "data:video/mp4;base64,AAAAIGZ0eXBpc29t";
    const input = {
      messages: [
        {
          content: [
            {
              type: "video_url",
              video_url: {
                url: base64Video,
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);

    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe(base64Video);
    expect(result.media[0].name).toContain("Base64 Video");
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.VIDEO);
  });

  it("should extract base64 images even from video_url field", () => {
    // Base64 URLs don't have extensions to check, so they bypass validation
    // and get extracted by both video and image regex patterns
    const base64Image = "data:image/png;base64,iVBORw0KGgoAAAA";
    const input = {
      messages: [
        {
          content: [
            {
              type: "video_url",
              video_url: {
                url: base64Image,
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);

    // Base64 image URL should be deduplicated and extracted as image
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe(base64Image);
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.IMAGE);
  });
});

describe("SVG data URI extraction", () => {
  it("should extract SVG data URI images", () => {
    // Simple SVG: red circle on white background
    const svgDataURI =
      "data:image/svg+xml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHdpZHRoPSIxMDAiIGhlaWdodD0iMTAwIj48cmVjdCB3aWR0aD0iMTAwIiBoZWlnaHQ9IjEwMCIgZmlsbD0id2hpdGUiLz48Y2lyY2xlIGN4PSI1MCIgY3k9IjUwIiByPSI0MCIgZmlsbD0icmVkIi8+PC9zdmc+";
    const input = { text: `Check this SVG: ${svgDataURI}` };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe(svgDataURI);
    expect(result.media[0].name).toBe("Base64: [image_0]");
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.IMAGE);
    expect(result.formattedData).toEqual({
      text: "Check this SVG: [image_0]",
    });
  });

  it("should extract SVG in complex nested object", () => {
    const svgDataURI = "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=";
    const input = {
      messages: [
        {
          role: "user",
          content: [{ type: "text", text: `Here is an SVG: ${svgDataURI}` }],
        },
      ],
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe(svgDataURI);
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.IMAGE);
  });

  it("should extract multiple SVG data URIs", () => {
    const svg1 = "data:image/svg+xml;base64,PHN2ZyBpZD0iMSI+PC9zdmc+";
    const svg2 = "data:image/svg+xml;base64,PHN2ZyBpZD0iMiI+PC9zdmc+";
    const input = { text: `SVG 1: ${svg1} and SVG 2: ${svg2}` };

    const result = processInputData(input);
    expect(result.media).toHaveLength(2);
    expect(result.media[0].url).toBe(svg1);
    expect(result.media[0].name).toBe("Base64: [image_0]");
    expect(result.media[1].url).toBe(svg2);
    expect(result.media[1].name).toBe("Base64: [image_1]");
  });

  it("should extract SVG alongside other image formats", () => {
    const svgDataURI = "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=";
    const pngDataURI = "data:image/png;base64,iVBORw0KGgo";
    const jpegDataURI = "data:image/jpeg;base64,/9j/";
    const input = {
      text: `SVG: ${svgDataURI}, PNG: ${pngDataURI}, JPEG: ${jpegDataURI}`,
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(3);

    // All should be extracted as images
    expect(result.media.every((m) => m.type === ATTACHMENT_TYPE.IMAGE)).toBe(
      true,
    );

    // Verify each URL is present
    expect(result.media.some((m) => m.url === svgDataURI)).toBe(true);
    expect(result.media.some((m) => m.url === pngDataURI)).toBe(true);
    expect(result.media.some((m) => m.url === jpegDataURI)).toBe(true);
  });
});

describe("Audio content extraction", () => {
  it("should extract audio from input_audio content type", () => {
    const input = {
      messages: [
        {
          role: "user",
          content: [
            {
              type: "text",
              text: "I'm sending you an audio sample.",
            },
            {
              type: "input_audio",
              input_audio: {
                data: "[audio_0]",
                format: "wav",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.AUDIO);
    expect(result.media[0].url).toContain("data:audio/wav;base64,");
  });

  it("should extract multiple audio samples from input_audio", () => {
    const input = {
      messages: [
        {
          role: "user",
          content: [
            {
              type: "text",
              text: "I'm sending you two identical audio samples.",
            },
            {
              type: "input_audio",
              input_audio: {
                data: "[audio_0]",
                format: "wav",
              },
            },
            {
              type: "input_audio",
              input_audio: {
                data: "[audio_1]",
                format: "wav",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);
    expect(
      result.media.filter((m) => m.type === ATTACHMENT_TYPE.AUDIO),
    ).toHaveLength(2);
  });

  it("should extract audio from message-level audio field", () => {
    const input = {
      messages: [
        {
          role: "assistant",
          content: null,
          audio: {
            id: "audio_123",
            data: "[output-audio.wav]",
            expires_at: 1768566966,
            transcript: "This is the transcript.",
          },
        },
      ],
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.AUDIO);
    expect(result.media[0].url).toContain("data:audio/");
  });

  it("should handle audio_url content type", () => {
    const input = {
      messages: [
        {
          content: [
            {
              type: "audio_url",
              audio_url: {
                url: "https://example.com/audio.mp3",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe("https://example.com/audio.mp3");
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.AUDIO);
  });

  it("should extract base64 audio from data URI", () => {
    const base64Audio = "data:audio/mp3;base64,SUQzBAAAAAAAI1RTU0UAAAA";
    const input = { text: `Listen to this: ${base64Audio}` };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].url).toBe(base64Audio);
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.AUDIO);
  });

  it("should handle audio file content type", () => {
    const input = {
      messages: [
        {
          content: [
            {
              type: "file",
              file: {
                file_id: "file_123",
                format: "audio/mpeg",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);
    expect(result.media).toHaveLength(1);
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.AUDIO);
  });

  it("should not misidentify audio placeholders as images", () => {
    // This is the key test case from the bug report
    const input = {
      messages: [
        {
          role: "user",
          content: [
            {
              type: "text",
              text: "I'm sending you two identical audio samples. Please confirm you received them.",
            },
            {
              type: "input_audio",
              input_audio: {
                data: "[audio_0]",
                format: "wav",
              },
            },
            {
              type: "input_audio",
              input_audio: {
                data: "[audio_1]",
                format: "wav",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);

    // Should have 2 audio items, not images
    const audioItems = result.media.filter(
      (m) => m.type === ATTACHMENT_TYPE.AUDIO,
    );
    const imageItems = result.media.filter(
      (m) => m.type === ATTACHMENT_TYPE.IMAGE,
    );

    expect(audioItems).toHaveLength(2);
    expect(imageItems).toHaveLength(0);
  });

  it("should not misidentify WAV audio base64 as WebP images", () => {
    // WAV files start with RIFF (UklGR in base64) just like WebP
    // But WAV has "WAVE" at bytes 8-11, WebP has "WEBP"
    const wavBase64 = "UklGRqxYAQBXQVZFZm10IBAAAA"; // Real WAV file header
    const input = {
      messages: [
        {
          role: "user",
          content: [
            {
              type: "input_audio",
              input_audio: {
                data: wavBase64,
                format: "wav",
              },
            },
          ],
        },
      ],
    };

    const result = processInputData(input);

    // Should detect as audio, not image
    expect(result.media).toHaveLength(1);
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.AUDIO);
    expect(result.media[0].url).toContain("data:audio/wav");
  });

  it("should still detect WebP images correctly", () => {
    // WebP files also start with RIFF but have "WEBP" at bytes 8-11
    const webpBase64 = "UklGRgAAAABXRUJQVlA4"; // WebP header
    const input = {
      text: `Image: ${webpBase64}`,
    };

    const result = processInputData(input);

    // Should detect as image
    expect(result.media).toHaveLength(1);
    expect(result.media[0].type).toBe(ATTACHMENT_TYPE.IMAGE);
    expect(result.media[0].url).toContain("data:image/webp");
  });
});

describe("extractWrappedAttachmentPlaceholder", () => {
  it("should recover the bare placeholder from a wrapped data URI", () => {
    expect(
      extractWrappedAttachmentPlaceholder(
        "data:image/jpeg;base64,[input-attachment-91191840-1779213979772-sdk.jpg]",
      ),
    ).toBe("[input-attachment-91191840-1779213979772-sdk.jpg]");
  });

  it.each([
    ["data:audio/wav;base64,[output-attachment-1-2-sdk.wav]"],
    ["data:application/pdf;base64,[metadata-attachment-3-4-sdk.pdf]"],
  ])("should recover the placeholder regardless of mime type (%s)", (value) => {
    expect(extractWrappedAttachmentPlaceholder(value)).not.toBeNull();
  });

  it("should return null for a bare placeholder (no prefix to strip)", () => {
    expect(
      extractWrappedAttachmentPlaceholder("[input-attachment-1-2-sdk.jpg]"),
    ).toBeNull();
  });

  it("should return null for a genuine base64 data URI", () => {
    expect(
      extractWrappedAttachmentPlaceholder("data:image/png;base64,iVBORw0KGgo"),
    ).toBeNull();
  });

  it("should not match when extra characters surround the placeholder", () => {
    expect(
      extractWrappedAttachmentPlaceholder(
        "prefix data:image/jpeg;base64,[input-attachment-1-2-sdk.jpg] suffix",
      ),
    ).toBeNull();
  });
});

describe("parse* helpers bail on wrapped attachment placeholders", () => {
  it("parseImageValue returns undefined for a wrapped image placeholder", () => {
    expect(
      parseImageValue("data:image/jpeg;base64,[input-attachment-1-2-sdk.jpg]"),
    ).toBeUndefined();
  });

  it("parseImageValue still parses a genuine base64 image", () => {
    const result = parseImageValue("data:image/png;base64,iVBORw0KGgo");
    expect(result).toEqual({
      url: "data:image/png;base64,iVBORw0KGgo",
      name: "Base64 Image",
    });
  });

  it("parseVideoValue returns undefined for a wrapped video placeholder", () => {
    expect(
      parseVideoValue("data:video/mp4;base64,[output-attachment-1-2-sdk.mp4]"),
    ).toBeUndefined();
  });

  it("parseAudioValue returns undefined for a wrapped audio placeholder", () => {
    expect(
      parseAudioValue("data:audio/wav;base64,[output-attachment-1-2-sdk.wav]"),
    ).toBeUndefined();
  });
});

describe("isBackendAttachmentPlaceholder", () => {
  it("should accept a bare backend placeholder", () => {
    expect(
      isBackendAttachmentPlaceholder("[input-attachment-1-2-sdk.jpg]"),
    ).toBe(true);
  });

  it("should reject a placeholder still wrapped in a data URI prefix", () => {
    expect(
      isBackendAttachmentPlaceholder(
        "data:image/jpeg;base64,[input-attachment-1-2-sdk.jpg]",
      ),
    ).toBe(false);
  });
});

describe("detectBase64MimeType", () => {
  it.each([
    ["png", "iVBORw0KGgoAAAAAAAAAAA==", "image/png"],
    ["jpeg", "/9j/4AAAAAAAAAAA", "image/jpeg"],
    ["gif", "R0lGODlhAAAAAAAA", "image/gif"],
    ["webp (RIFF WEBP)", "UklGRiQAAABXRUJQVlA4IA==", "image/webp"],
    ["wav (RIFF WAVE)", "UklGRiQAAABXQVZFZm10IA==", "audio/wav"],
    ["mp3 with an ID3 tag", "SUQzBAAAAAAAAAAA", "audio/mpeg"],
    ["mp3 frame", "//uQxAAAAAAAAAAA", "audio/mpeg"],
    ["ogg", "T2dnUwACAAAAAAAA", "audio/ogg"],
    ["flac", "ZkxhQwAAAAAAAAAA", "audio/flac"],
    ["webm", "GkXfowAAAAAAAAAA", "audio/webm"],
    ["MPEG-2 mp3 frame without an ID3 tag", "//NkxAAAAAAAAAAA", "audio/mpeg"],
    ["MPEG-2.5 mp3 frame", "/+NkxAAAAAAAAAAA", "audio/mpeg"],
    ["AAC ADTS (MPEG-4)", "//FQgAIf/AAAAAAA", "audio/aac"],
    ["AAC ADTS (MPEG-2)", "//lQgAIf/AAAAAAA", "audio/aac"],
    ["m4a (ftyp M4A)", "AAAAIGZ0eXBNNEEgAAAAAA==", "audio/mp4"],
    ["mp4 (ftyp isom)", "AAAAIGZ0eXBpc29tAAACAA==", "video/mp4"],
  ])("detects %s", (_, base64, expected) => {
    expect(detectBase64MimeType(base64)).toBe(expected);
  });

  it.each([
    ["an unknown RIFF format (AVI)", "UklGRiQAAABBVkkgTElTVA=="],
    ["an unknown signature", "aGVsbG8gd29ybGQh"],
    ["an empty string", ""],
    ["an undecodable RIFF payload", "UklGR!!!"],
    ["an undecodable payload", "!!!!"],
    ["a frame sync with the reserved layer bits", "/+FQgAIf/AAAAAAA"],
  ])("returns undefined for %s", (_, base64) => {
    expect(detectBase64MimeType(base64)).toBeUndefined();
  });
});
