import React from "react";
import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import StudioRunsPausedNotice from "./StudioRunsPausedNotice";

const { isEnabled } = vi.hoisted(() => ({ isEnabled: vi.fn() }));

vi.mock("@/contexts/feature-toggles-provider", () => ({
  useIsFeatureEnabled: (feature: FeatureToggleKeys) => isEnabled(feature),
}));

describe("StudioRunsPausedNotice", () => {
  it("says the Studio is limited when new runs are paused", () => {
    isEnabled.mockReturnValue(false);

    render(<StudioRunsPausedNotice />);

    expect(isEnabled).toHaveBeenCalledWith(
      FeatureToggleKeys.OPTIMIZATION_STUDIO_RUNS_ENABLED,
    );
    expect(
      screen.getByText("Optimization Studio is temporarily limited"),
    ).toBeInTheDocument();
  });

  it("renders nothing when new runs can start", () => {
    isEnabled.mockReturnValue(true);

    const { container } = render(<StudioRunsPausedNotice />);

    expect(container).toBeEmptyDOMElement();
  });
});
