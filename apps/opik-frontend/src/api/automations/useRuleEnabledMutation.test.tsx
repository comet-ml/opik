import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import omit from "lodash/omit";

import api from "@/api/api";
import useRuleEnabledMutation from "./useRuleEnabledMutation";

const toast = vi.hoisted(() => vi.fn());

vi.mock("@/api/api", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  default: { get: vi.fn(), patch: vi.fn() },
}));
vi.mock("@/ui/use-toast", () => ({ useToast: () => ({ toast }) }));

const SAVED_RULE = {
  id: "r1",
  name: "Accuracy",
  projects: [
    { project_id: "p1", project_name: "One" },
    { project_id: "p2", project_name: "Two" },
  ],
  sampling_rate: 0.1,
  enabled: true,
  trigger_scope: "both",
  filters: [{ field: "tags", operator: "contains", value: "prod" }],
  type: "llm_as_judge",
  code: { messages: [], schema: [] },
  created_at: "2026-12-01T00:00:00Z",
  version: 7,
  field_added_later: "kept",
};

const renderMutation = () =>
  renderHook(() => useRuleEnabledMutation(), {
    wrapper: ({ children }: { children: React.ReactNode }) => (
      <QueryClientProvider client={new QueryClient()}>
        {children}
      </QueryClientProvider>
    ),
  });

describe("useRuleEnabledMutation", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(api.get).mockResolvedValue({ data: SAVED_RULE });
    vi.mocked(api.patch).mockResolvedValue({});
  });

  it("sends the whole saved rule back with only the switch changed", async () => {
    const { result } = renderMutation();

    result.current.mutate({ ruleId: "r1", enabled: false });

    await waitFor(() => expect(api.patch).toHaveBeenCalledOnce());
    expect(vi.mocked(api.patch).mock.calls[0][1]).toEqual({
      ...omit(SAVED_RULE, "projects"),
      project_ids: ["p1", "p2"],
      enabled: false,
    });
  });

  it("does not save anything when the rule can't be read", async () => {
    vi.mocked(api.get).mockRejectedValue(new Error("Network Error"));
    const { result } = renderMutation();

    result.current.mutate({ ruleId: "r1", enabled: false });

    await waitFor(() => expect(toast).toHaveBeenCalledOnce());
    expect(api.patch).not.toHaveBeenCalled();
  });
});
