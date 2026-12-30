import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import ApiKeyLoadError from "./ApiKeyLoadError";

describe("ApiKeyLoadError", () => {
  afterEach(cleanup);

  it("says the key couldn't load, in its own element, and retries on request", () => {
    const retry = vi.fn();
    render(<ApiKeyLoadError retry={retry} />);

    expect(screen.getByText("Couldn't load your API key.").tagName).toBe(
      "SPAN",
    );

    fireEvent.click(screen.getByRole("button", { name: "Try again" }));

    expect(retry).toHaveBeenCalledOnce();
  });
});
