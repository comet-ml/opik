import { fireEvent, render, screen } from "@testing-library/react";
import * as Sentry from "@sentry/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import SentryErrorBoundary from "./SentryErrorBoundary";

let shouldThrow = false;
const Page = () => {
  if (shouldThrow) throw new Error("render failed");
  return <p>Page content</p>;
};

describe("SentryErrorBoundary when Sentry is not started", () => {
  beforeEach(() => {
    vi.spyOn(console, "error").mockImplementation(() => {});
    expect(Sentry.getClient()).toBeUndefined();
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("shows the error page, and Continue renders the page again", () => {
    shouldThrow = true;
    render(<Page />, { wrapper: SentryErrorBoundary });
    expect(screen.getByText("Something went wrong")).toBeInTheDocument();

    shouldThrow = false;
    fireEvent.click(screen.getByRole("button", { name: "Continue" }));
    expect(screen.getByText("Page content")).toBeInTheDocument();
  });
});
