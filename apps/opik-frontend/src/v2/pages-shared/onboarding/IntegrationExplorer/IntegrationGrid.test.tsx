import { afterEach, expect, it, vi } from "vitest";
import { cleanup, render, screen } from "@testing-library/react";
import { INTEGRATION_CATEGORIES } from "@/constants/integrations";
import IntegrationGrid from "./IntegrationGrid";

vi.mock("posthog-js/react", () => ({ useFeatureFlagVariantKey: () => null }));
vi.mock("@/contexts/theme-provider", () => ({
  useTheme: () => ({ themeMode: "light" }),
}));
vi.mock("./IntegrationExplorerContext", () => ({
  useIntegrationExplorer: () => ({
    activeTab: INTEGRATION_CATEGORIES.ALL,
    searchText: "",
  }),
}));
vi.mock("./components/IntegrationDetailsDialog", () => ({
  default: ({ pinHelp }: { pinHelp?: boolean }) =>
    pinHelp ? "help pinned" : "help at the end",
}));
vi.mock("./components/RequestIntegrationDialog", () => ({
  default: () => null,
}));

afterEach(cleanup);

const TEST_ONLY = [
  "Python SDK",
  "TypeScript SDK",
  "Vercel AI SDK",
  "help pinned",
];
const CONTROL_ONLY = ["Function decorators", "help at the end"];

it.each([
  [true, TEST_ONLY, CONTROL_ONLY],
  [false, CONTROL_ONLY, TEST_ONLY],
])("with the first trace test %s", (isFirstTraceTest, shown, hidden) => {
  render(<IntegrationGrid isFirstTraceTest={isFirstTraceTest} />);

  shown.forEach((text) => expect(screen.getByText(text)).toBeInTheDocument());
  hidden.forEach((text) =>
    expect(screen.queryByText(text)).not.toBeInTheDocument(),
  );
  expect(screen.getByText("OpenAI")).toBeInTheDocument();
});
