import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";

import RuleLogs from "./RuleLogs";

const query = vi.hoisted(() => ({ current: {} as Record<string, unknown> }));

vi.mock("@/api/automations/useRulesLogsList", () => ({
  default: () => query.current,
}));

const EMPTY_TEXT = "There are no logs for this rule.";

describe("RuleLogs", () => {
  const refetch = vi.fn();

  beforeEach(() => vi.clearAllMocks());

  it("offers a retry when the logs fail to load", () => {
    query.current = { isError: true, isPending: false, refetch };
    render(<RuleLogs ruleId="r1" />);

    expect(screen.getByText("Couldn't load logs")).toBeInTheDocument();
    expect(screen.queryByText(EMPTY_TEXT)).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(refetch).toHaveBeenCalledOnce();
  });

  it("says there are no logs only when they loaded and are empty", () => {
    query.current = { data: { content: [] }, isPending: false, refetch };
    render(<RuleLogs ruleId="r1" />);

    expect(screen.getByText(EMPTY_TEXT)).toBeInTheDocument();
    expect(screen.queryByText("Couldn't load logs")).not.toBeInTheDocument();
  });
});
