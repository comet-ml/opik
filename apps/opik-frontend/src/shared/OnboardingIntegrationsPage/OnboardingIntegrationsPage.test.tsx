import React from "react";
import { expect, it } from "vitest";
import { render, screen } from "@testing-library/react";
import OnboardingIntegrationsPage from "./OnboardingIntegrationsPage";

const part = (name: string) => {
  const Part = ({
    children,
  }: {
    children?: React.ReactNode;
    onSkip?: () => void;
    isFirstTraceTest?: boolean;
  }) => (
    <div>
      {name}
      {children}
    </div>
  );
  return Part;
};
const Explorer = Object.assign(part("explorer"), {
  Search: part("search"),
  QuickInstall: part("quick install"),
  TypeScriptSDK: part("typescript card"),
  GetHelp: part("help"),
  CopyApiKey: part("copy key"),
  Skip: part("skip"),
  Tabs: part("tabs"),
  Grid: part("grid"),
  FirstTrace: part("first trace"),
});

it.each([
  [false, ["copy key", "quick install", "typescript card"], ["first trace"]],
  [true, ["first trace"], ["copy key", "quick install", "typescript card"]],
])(
  "with the first trace section %s, shows the key and the AI prompt only once",
  (showFirstTrace, shown, hidden) => {
    render(
      <OnboardingIntegrationsPage
        IntegrationExplorer={Explorer}
        source="get-started"
        showFirstTrace={showFirstTrace}
      />,
    );

    [...shown, "skip", "grid"].forEach((text) =>
      expect(screen.getByText(text)).toBeInTheDocument(),
    );
    hidden.forEach((text) =>
      expect(screen.queryByText(text)).not.toBeInTheDocument(),
    );
  },
);
