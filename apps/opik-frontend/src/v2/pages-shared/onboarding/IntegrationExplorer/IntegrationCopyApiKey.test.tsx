import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  cleanup,
  fireEvent,
  render,
  screen,
  within,
} from "@testing-library/react";
import copy from "clipboard-copy";
import { TooltipProvider } from "@/ui/tooltip";
import { trackEvent } from "@/lib/analytics/tracking";
import IntegrationCopyApiKey from "./IntegrationCopyApiKey";

let mockApiKey = "";
vi.mock("@/api/auth/useUserApiKey", () => ({
  default: () => mockApiKey,
}));
vi.mock("posthog-js/react", () => ({ useFeatureFlagVariantKey: () => null }));
vi.mock("clipboard-copy", () => ({ default: vi.fn() }));
vi.mock("@/shared/CodeMirrorEditor/CodeMirrorEditor", () => ({
  default: ({ value }: { value: string }) => <pre>{value}</pre>,
}));
vi.mock("./IntegrationExplorerContext", () => ({
  useIntegrationExplorer: () => ({ source: "get-started" }),
}));
vi.mock("@/lib/analytics/tracking", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/lib/analytics/tracking")>()),
  trackEvent: vi.fn(),
}));

const renderButton = (apiKey: string) => {
  mockApiKey = apiKey;
  render(
    <TooltipProvider>
      <IntegrationCopyApiKey />
    </TooltipProvider>,
  );
};

describe("IntegrationCopyApiKey", () => {
  beforeEach(() => vi.clearAllMocks());
  afterEach(cleanup);

  it("copies the key, then shows the setup command and the key again", () => {
    renderButton("test-api-key");
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Copy API key" }));

    expect(copy).toHaveBeenLastCalledWith("test-api-key");
    expect(trackEvent).toHaveBeenLastCalledWith(
      "opik_onboarding_api_key_copied",
      expect.objectContaining({ location: "get-started" }),
    );

    const panel = within(screen.getByRole("dialog"));
    fireEvent.click(panel.getAllByRole("button")[0]);
    expect(copy).toHaveBeenLastCalledWith("uvx opik configure");
    expect(trackEvent).toHaveBeenLastCalledWith(
      "opik_onboarding_setup_copied",
      expect.objectContaining({ location: "get-started" }),
    );

    const uvLink = panel.getByRole("link", { name: "Install uv" });
    expect(uvLink).toHaveAttribute(
      "href",
      "https://docs.astral.sh/uv/getting-started/installation/",
    );
    fireEvent.click(uvLink);
    expect(trackEvent).toHaveBeenLastCalledWith(
      "opik_onboarding_uv_install_clicked",
      expect.objectContaining({ location: "get-started" }),
    );

    fireEvent.click(panel.getByRole("button", { name: "Copy API key" }));
    expect(copy).toHaveBeenLastCalledWith("test-api-key");
    expect(trackEvent).toHaveBeenLastCalledWith(
      "opik_onboarding_api_key_copied",
      expect.objectContaining({ location: "setup-panel" }),
    );
    expect(screen.getByRole("dialog")).toBeInTheDocument();
  });

  it("shows nothing without an API key", () => {
    renderButton("");
    expect(screen.queryByRole("button")).not.toBeInTheDocument();
  });
});
