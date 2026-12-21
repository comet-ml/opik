import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { TooltipProvider } from "@/ui/tooltip";
import ExportToButton from "./ExportToButton";

const { saveAs } = vi.hoisted(() => ({ saveAs: vi.fn() }));

vi.mock("file-saver", () => ({ default: { saveAs } }));

const ROWS = [{ model: "-acme", note: "=1+1" }];
const CSV_ROWS = [{ model: "'-acme", note: "'=1+1" }];

const renderButton = (
  props: Partial<React.ComponentProps<typeof ExportToButton>>,
) =>
  render(
    <TooltipProvider>
      <ExportToButton
        disabled={false}
        generateFileName={(extension) => `prices.${extension}`}
        getData={() => ROWS}
        {...props}
      />
    </TooltipProvider>,
  );

const exportAs = async (format: "CSV" | "JSON") => {
  fireEvent.pointerDown(screen.getByRole("button"), {
    button: 0,
    ctrlKey: false,
    pointerType: "mouse",
  });
  fireEvent.click(await screen.findByText(`Export as ${format}`));
  await waitFor(() => expect(saveAs).toHaveBeenCalledTimes(1));
  const [blob, fileName] = saveAs.mock.calls[0];
  return { text: await (blob as Blob).text(), fileName };
};

describe("ExportToButton", () => {
  beforeEach(() => {
    saveAs.mockReset();
  });

  it("writes the CSV from getData when no CSV rows are given", async () => {
    renderButton({});

    const { text, fileName } = await exportAs("CSV");

    expect(fileName).toBe("prices.csv");
    expect(text).toBe("model,note\n-acme,=1+1");
  });

  it("writes the CSV from getCsvData when it is given", async () => {
    renderButton({ getCsvData: () => CSV_ROWS });

    const { text } = await exportAs("CSV");

    expect(text).toBe("model,note\n'-acme,'=1+1");
  });

  it("keeps writing the JSON from getData", async () => {
    renderButton({ getCsvData: () => CSV_ROWS });

    const { text, fileName } = await exportAs("JSON");

    expect(fileName).toBe("prices.json");
    expect(JSON.parse(text)).toEqual(ROWS);
  });
});
