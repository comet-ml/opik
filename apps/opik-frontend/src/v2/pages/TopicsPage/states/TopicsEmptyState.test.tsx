import React from "react";
import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { THEME_MODE } from "@/constants/theme";

vi.mock("@/contexts/theme-provider", () => ({
  useTheme: () => ({ themeMode: THEME_MODE.LIGHT }),
}));

import TopicsEmptyState from "./TopicsEmptyState";

describe("TopicsEmptyState", () => {
  it("shows the progress to the first topics", () => {
    render(<TopicsEmptyState traces={35} minTraces={100} />);

    const bar = screen.getByRole("progressbar", {
      name: "Traces in the last 30 days",
    });
    expect(bar).toHaveAttribute("aria-valuenow", "35");
    expect(bar).toHaveAttribute("aria-valuemax", "100");
    expect(screen.getByText("35/100")).toBeInTheDocument();
    expect(
      screen.getByText(
        "Nothing to set up. Your first topics will appear automatically once this project has 100 traces, and refresh every day after that.",
      ),
    ).toBeInTheDocument();
  });
});
