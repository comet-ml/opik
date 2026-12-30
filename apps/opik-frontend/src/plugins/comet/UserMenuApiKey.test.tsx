import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import copy from "clipboard-copy";
import UserMenuApiKey from "./UserMenuApiKey";

let keyState = { apiKey: "", isLoading: false, isError: false };
const retry = vi.fn();

vi.mock("@/api/auth/useUserApiKey", () => ({
  default: () => keyState.apiKey,
  useUserApiKeyState: () => ({ ...keyState, retry }),
}));
vi.mock("clipboard-copy", () => ({ default: vi.fn() }));

const renderRow = () => render(<UserMenuApiKey workspaceName="team-a" />);

describe("UserMenuApiKey", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    keyState = { apiKey: "test-api-key", isLoading: false, isError: false };
  });

  afterEach(cleanup);

  it("shows the masked key and copies the full key", () => {
    renderRow();

    expect(screen.getByText("test-a*****************")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Copy API key" }));
    expect(copy).toHaveBeenCalledExactlyOnceWith("test-api-key");
  });

  it("shows neither a key nor a copy button while the key loads", () => {
    keyState = { apiKey: "", isLoading: true, isError: false };
    renderRow();

    expect(screen.queryByText(/\*{5}/)).not.toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: "Copy API key" }),
    ).not.toBeInTheDocument();
    expect(
      screen.queryByText("Couldn't load your API key."),
    ).not.toBeInTheDocument();
  });

  it("offers a retry instead of a key when the key fails to load", () => {
    keyState = { apiKey: "", isLoading: false, isError: true };
    renderRow();

    expect(screen.getByText("Couldn't load your API key.")).toBeInTheDocument();
    expect(screen.queryByText(/\*{5}/)).not.toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: "Copy API key" }),
    ).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(retry).toHaveBeenCalledOnce();
  });

  it("keeps the link to the API key settings in every state", () => {
    for (const state of [
      { apiKey: "test-api-key", isLoading: false, isError: false },
      { apiKey: "", isLoading: true, isError: false },
      { apiKey: "", isLoading: false, isError: true },
    ]) {
      keyState = state;
      const { container, unmount } = renderRow();
      expect(container.querySelector("a")?.getAttribute("href")).toContain(
        "account-settings/apiKeys",
      );
      unmount();
    }
  });
});
