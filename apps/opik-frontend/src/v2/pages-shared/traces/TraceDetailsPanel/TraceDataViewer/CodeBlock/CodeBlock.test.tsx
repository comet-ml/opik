import React from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { TooltipProvider } from "@/ui/tooltip";
import { CodeOutput } from "@/shared/SyntaxHighlighter/types";
import CodeBlock from "./CodeBlock";

// Shows the generated text instead of mounting CodeMirror
vi.mock("./CodeBlockBody", () => ({
  default: ({ code }: { code: CodeOutput }) => (
    <pre data-testid="code-body">{code.message}</pre>
  ),
}));

const copyMock = vi.hoisted(() => vi.fn());
vi.mock("clipboard-copy", () => ({ default: copyMock }));

// What the Google GenAI integration logs as a span input
const dataWithNulls = {
  contents: "Hi",
  config: { temperature: 0.2, top_p: null, safety_settings: null },
};

const renderBlock = (props: Partial<React.ComponentProps<typeof CodeBlock>>) =>
  render(
    <TooltipProvider>
      <CodeBlock title="Input" data={dataWithNulls} {...props} />
    </TooltipProvider>,
  );

const body = () => screen.getByTestId("code-body").textContent ?? "";
const toggle = (name: string) => screen.queryByRole("button", { name });

describe("CodeBlock hide null values", () => {
  afterEach(() => {
    window.localStorage.clear();
    copyMock.mockClear();
  });

  it("is not offered unless the block opts in", () => {
    renderBlock({});

    expect(toggle("Hide null values")).toBeNull();
    expect(body()).toContain("top_p");
  });

  it("is not offered when the data has no null keys", () => {
    renderBlock({ withHideNulls: true, data: { a: 1, list: [null] } });

    expect(toggle("Hide null values")).toBeNull();
  });

  it("hides and shows null keys at any depth", () => {
    renderBlock({ withHideNulls: true });

    expect(body()).toContain("top_p");
    expect(body()).toContain("safety_settings");

    fireEvent.click(toggle("Hide null values")!);

    expect(body()).not.toContain("top_p");
    expect(body()).not.toContain("safety_settings");
    expect(body()).toContain("temperature");
    expect(toggle("Show null values")!.getAttribute("aria-pressed")).toBe(
      "true",
    );

    fireEvent.click(toggle("Show null values")!);

    expect(body()).toContain("top_p");
  });

  it("remembers the choice per panel, like the YAML/JSON mode", () => {
    const { unmount } = renderBlock({
      withHideNulls: true,
      preserveKey: "input-panel",
    });
    fireEvent.click(toggle("Hide null values")!);
    unmount();

    // Another panel keeps showing its nulls
    const other = renderBlock({
      withHideNulls: true,
      preserveKey: "output-panel",
    });
    expect(body()).toContain("top_p");
    other.unmount();

    // The same panel on the next span still hides them
    renderBlock({ withHideNulls: true, preserveKey: "input-panel" });
    expect(body()).not.toContain("top_p");
    expect(toggle("Show null values")).not.toBeNull();
  });

  it("does not share the choice between panels without a preserveKey", () => {
    render(
      <TooltipProvider>
        <CodeBlock title="Input" data={dataWithNulls} withHideNulls />
        <CodeBlock title="Metadata" data={dataWithNulls} withHideNulls />
      </TooltipProvider>,
    );

    fireEvent.click(
      screen.getAllByRole("button", { name: "Hide null values" })[0],
    );

    const [input, metadata] = screen
      .getAllByTestId("code-body")
      .map((el) => el.textContent);
    expect(input).not.toContain("top_p");
    expect(metadata).toContain("top_p");
  });

  it("shows how many nulls are hidden", () => {
    renderBlock({ withHideNulls: true });
    expect(screen.queryByText(/hidden/)).toBeNull();

    fireEvent.click(toggle("Hide null values")!);
    expect(screen.getByText("2 nulls hidden")).not.toBeNull();

    fireEvent.click(toggle("Show null values")!);
    expect(screen.queryByText(/hidden/)).toBeNull();
  });

  it("drops the label while the search box is open", () => {
    renderBlock({ withHideNulls: true, withSearch: true });
    fireEvent.click(toggle("Hide null values")!);
    expect(screen.queryByText("2 nulls hidden")).not.toBeNull();

    fireEvent.click(screen.getByRole("button", { name: "Search" }));
    expect(screen.queryByText(/hidden/)).toBeNull();
    // Nothing is typed yet, so the nulls stay hidden
    expect(body()).not.toContain("top_p");

    fireEvent.click(screen.getByRole("button", { name: "Close search" }));
    expect(screen.queryByText("2 nulls hidden")).not.toBeNull();
  });

  it("says 1 null hidden for a single null", () => {
    renderBlock({ withHideNulls: true, data: { a: 1, b: null } });
    fireEvent.click(toggle("Hide null values")!);

    expect(screen.getByText("1 null hidden")).not.toBeNull();
  });

  it("copies the full data, nulls included, while nulls are hidden", () => {
    renderBlock({ withHideNulls: true });
    fireEvent.click(toggle("Hide null values")!);
    fireEvent.click(screen.getByRole("button", { name: "Copy" }));

    expect(copyMock).toHaveBeenCalledTimes(1);
    expect(copyMock.mock.calls[0][0]).toContain("top_p: null");
    expect(copyMock.mock.calls[0][0]).toContain("safety_settings: null");
  });

  it("shows the nulls again while a search is active", () => {
    window.localStorage.setItem(
      "input-panel-hide-null-values",
      JSON.stringify(true),
    );
    const { rerender } = renderBlock({
      withHideNulls: true,
      preserveKey: "input-panel",
    });
    expect(body()).not.toContain("top_p");

    const searching = (
      <TooltipProvider>
        <CodeBlock
          title="Input"
          data={dataWithNulls}
          withHideNulls
          preserveKey="input-panel"
          search="top"
        />
      </TooltipProvider>
    );
    rerender(searching);

    expect(body()).toContain("top_p");
    expect(screen.queryByText(/hidden/)).toBeNull();
    // The choice itself is kept for when the search is cleared
    expect(toggle("Show null values")).not.toBeNull();
  });

  describe("with a Pretty mode", () => {
    // An OpenAI chat request as the SDK logs it, with unset optional fields
    const openaiInput = {
      messages: [{ role: "user", content: "Hi" }],
      model: "gpt-4o",
      tools: null,
      response_format: null,
    };

    it("is not offered while the block shows Pretty mode", () => {
      renderBlock({
        withHideNulls: true,
        data: openaiInput,
        prettifyConfig: { fieldType: "input" },
      });

      expect(toggle("Hide null values")).toBeNull();
    });

    it("is offered once the block is switched to JSON", () => {
      window.localStorage.setItem("input-mode", JSON.stringify("json"));
      renderBlock({
        withHideNulls: true,
        data: openaiInput,
        prettifyConfig: { fieldType: "input" },
        preserveKey: "input-mode",
      });

      expect(body()).toContain('"tools": null');
      fireEvent.click(toggle("Hide null values")!);
      expect(body()).not.toContain("tools");
      expect(body()).toContain('"model": "gpt-4o"');
    });

    it("is offered when Pretty mode falls back to YAML", () => {
      renderBlock({
        withHideNulls: true,
        data: { settings: { seed: 1, stop: null } },
        prettifyConfig: { fieldType: "input" },
      });

      fireEvent.click(toggle("Hide null values")!);
      expect(body()).toContain("seed: 1");
      expect(body()).not.toContain("stop");
    });

    it("stays in YAML when hiding nulls makes the data prettifiable", () => {
      renderBlock({
        withHideNulls: true,
        data: { topic: "AI", style: null },
        prettifyConfig: { fieldType: "input" },
      });
      expect(body()).toContain("topic: AI");
      expect(screen.queryByText("YAML")).not.toBeNull();

      fireEvent.click(toggle("Hide null values")!);

      expect(body()).toContain("topic: AI");
      expect(body()).not.toContain("style");
      expect(screen.queryByText("YAML")).not.toBeNull();
      expect(screen.queryByText(/Pretty/)).toBeNull();
    });
  });
});
