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

  it("remembers the choice for the next block", () => {
    const { unmount } = renderBlock({ withHideNulls: true });
    fireEvent.click(toggle("Hide null values")!);
    unmount();

    renderBlock({ withHideNulls: true, title: "Output" });

    expect(body()).not.toContain("top_p");
    expect(toggle("Show null values")).not.toBeNull();
  });
});
