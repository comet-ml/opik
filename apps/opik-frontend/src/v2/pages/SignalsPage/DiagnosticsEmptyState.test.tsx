import { describe, it, expect, vi, beforeEach } from "vitest";
import type { JSX } from "react";
import { render, screen, fireEvent } from "@testing-library/react";

vi.mock("@/contexts/theme-provider", () => ({
  useTheme: () => ({ themeMode: "light" }),
}));

const plugins = vi.hoisted(() => ({
  BillingLink: undefined as
    | ((props: { label?: string }) => JSX.Element)
    | undefined,
}));

vi.mock("@/store/PluginsStore", () => ({
  default: (selector: (state: typeof plugins) => unknown) => selector(plugins),
}));

import DiagnosticsEmptyState from "./DiagnosticsEmptyState";

const props = {
  awaitsAutoFirstRun: false,
  traceCount: 0,
  isOutOfCredits: false,
  canRunDiagnostics: true,
  onRun: vi.fn(),
  isRunPending: false,
};

describe("DiagnosticsEmptyState", () => {
  beforeEach(() => {
    plugins.BillingLink = undefined;
  });

  describe("awaiting the automatic first run", () => {
    const awaiting = { ...props, awaitsAutoFirstRun: true };

    it("reports progress toward the threshold", () => {
      render(<DiagnosticsEmptyState {...awaiting} traceCount={20} />);

      expect(screen.getByText("20/100")).toBeInTheDocument();
      expect(screen.getByText("Traces in the last 7 days")).toBeInTheDocument();
      expect(screen.getByRole("progressbar")).toHaveAttribute(
        "aria-valuenow",
        "20",
      );
    });

    it("fills the bar in proportion below the threshold", () => {
      render(<DiagnosticsEmptyState {...awaiting} traceCount={20} />);

      expect(screen.getByRole("progressbar").firstElementChild).toHaveStyle({
        width: "20%",
      });
    });

    it("caps the bar and the counter once the count passes the threshold", () => {
      render(<DiagnosticsEmptyState {...awaiting} traceCount={250} />);

      expect(screen.getByText("100/100")).toBeInTheDocument();
      expect(screen.getByRole("progressbar").firstElementChild).toHaveStyle({
        width: "100%",
      });
    });

    it("says the run is imminent once the threshold is reached", () => {
      render(<DiagnosticsEmptyState {...awaiting} traceCount={100} />);

      expect(
        screen.getByText(
          /will start automatically within the next few minutes/,
        ),
      ).toBeInTheDocument();
    });

    it("says how the run is earned while still below the threshold", () => {
      render(<DiagnosticsEmptyState {...awaiting} traceCount={99} />);

      expect(
        screen.getByText(/Once you reach 100, your first diagnostic will run/),
      ).toBeInTheDocument();
    });

    it("offers no run button, since the run is coming automatically", () => {
      render(<DiagnosticsEmptyState {...awaiting} traceCount={20} />);

      expect(
        screen.queryByRole("button", { name: /Run your first diagnostic/ }),
      ).not.toBeInTheDocument();
    });
  });

  describe("not enrolled", () => {
    it("offers a run button instead of progress or docs", () => {
      const onRun = vi.fn();
      render(<DiagnosticsEmptyState {...props} onRun={onRun} />);

      expect(screen.queryByRole("progressbar")).not.toBeInTheDocument();
      expect(
        screen.queryByRole("link", { name: /Read docs/ }),
      ).not.toBeInTheDocument();

      fireEvent.click(
        screen.getByRole("button", { name: /Run your first diagnostic/ }),
      );
      expect(onRun).toHaveBeenCalled();
    });

    it("asks for credits instead of a run when the organization has none", () => {
      render(<DiagnosticsEmptyState {...props} isOutOfCredits={true} />);

      expect(
        screen.getByText("Add Ollie credits to run diagnostics"),
      ).toBeInTheDocument();
      expect(
        screen.queryByRole("button", { name: /Run your first diagnostic/ }),
      ).not.toBeInTheDocument();
      // Without the Comet plugin (OSS) there is nowhere to add credits, so no link.
      expect(
        screen.queryByRole("link", { name: /View billing/ }),
      ).not.toBeInTheDocument();
    });

    it("links to billing from the out-of-credits panel when the plugin provides it", () => {
      plugins.BillingLink = function BillingLinkStub({ label }) {
        return <a href="/billing">{label}</a>;
      };

      render(<DiagnosticsEmptyState {...props} isOutOfCredits={true} />);

      expect(
        screen.getByRole("link", { name: "View billing" }),
      ).toBeInTheDocument();
    });

    it("explains the missing permission instead of showing nothing at all", () => {
      render(<DiagnosticsEmptyState {...props} canRunDiagnostics={false} />);

      expect(
        screen.getByText(/Running a diagnostic needs write access/),
      ).toBeInTheDocument();
      expect(
        screen.getByRole("link", { name: /View docs/ }),
      ).toBeInTheDocument();
      expect(
        screen.queryByRole("button", { name: /Run your first diagnostic/ }),
      ).not.toBeInTheDocument();
    });
  });
});
