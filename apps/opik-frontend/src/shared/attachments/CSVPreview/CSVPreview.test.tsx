import { render, screen, within } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import CSVPreview from "./CSVPreview";

const renderCsv = (body: string, init?: ResponseInit) => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () => new Response(body, init)),
  );
  render(
    <QueryClientProvider client={new QueryClient()}>
      <CSVPreview url="/files/data.csv" />
    </QueryClientProvider>,
  );
};

const cellTexts = (row: HTMLElement) =>
  within(row)
    .getAllByRole("cell")
    .map((cell) => cell.textContent);

describe("CSVPreview", () => {
  beforeEach(() => {
    // happy-dom has no layout, and the virtualizer renders nothing in a zero-height container.
    vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockReturnValue(800);
    vi.spyOn(HTMLElement.prototype, "clientHeight", "get").mockReturnValue(400);
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it("shows values exactly as they are written in the file", async () => {
    renderCsv('﻿id,user.name,note\r\n007,Ann,"a, ""b"""\r\n1.50,Bob,\r\n');

    expect(
      (await screen.findAllByRole("columnheader")).map((h) => h.textContent),
    ).toEqual(["id", "user.name", "note"]);
    const [, first, second] = screen.getAllByRole("row");
    expect(cellTexts(first)).toEqual(["007", "Ann", 'a, "b"']);
    expect(cellTexts(second)).toEqual(["1.50", "Bob", ""]);
  });

  it("keeps repeated columns and values beyond the header", async () => {
    renderCsv("a,a\n1,2,3\n4");

    expect(await screen.findAllByRole("columnheader")).toHaveLength(3);
    const [, first, second] = screen.getAllByRole("row");
    expect(cellTexts(first)).toEqual(["1", "2", "3"]);
    expect(cellTexts(second)).toEqual(["4", "", ""]);
  });

  it("renders only the visible rows of a long file", async () => {
    const rows = Array.from({ length: 5000 }, (_, i) => `row-${i}`);
    renderCsv(["name", ...rows].join("\n"));

    expect(await screen.findByText("row-0")).toBeInTheDocument();
    expect(screen.queryByText("row-4999")).toBeNull();
    expect(screen.getAllByRole("row").length).toBeLessThan(50);
  });

  it.each([
    ["an empty file", "", undefined, /CSV file is empty/],
    ["an unclosed quote", 'a\n"b', undefined, /never closed/],
    ["an HTTP error", "<Error/>", { status: 403 }, /Failed to load.*403/],
    [
      "a file over the size limit",
      "a".repeat(5 * 1024 * 1024 + 1),
      undefined,
      /larger than 5 MB/,
    ],
  ])("explains %s", async (_, body, init, message) => {
    renderCsv(body, init);

    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(screen.queryByRole("table")).toBeNull();
  });
});
