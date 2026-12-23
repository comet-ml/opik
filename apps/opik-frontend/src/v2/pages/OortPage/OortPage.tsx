import React from "react";
import { Shapes } from "lucide-react";

import { cn } from "@/lib/utils";
import {
  OORT_COLOR_SOURCE,
  OORT_COLOR_TOKENS,
  OortColorToken,
  OortMode,
  oortCssVariables,
  oortGroup,
  oortHex,
  oortRef,
} from "@/oort/tokens";
import { OORT_SWATCH_CLASS } from "./oortSwatchClasses";

const GROUPS = [
  { id: "background", title: "Background" },
  { id: "text", title: "Text" },
  { id: "icon", title: "Icon" },
  { id: "border", title: "Border" },
  { id: "action", title: "Action" },
  { id: "status", title: "Status" },
  { id: "accent", title: "Accent" },
  { id: "chart", title: "Chart" },
];

const MODES: { id: OortMode; title: string }[] = [
  { id: "light", title: "Light" },
  { id: "dark", title: "Dark" },
];

const MODE_VARIABLES = {
  light: oortCssVariables("light") as React.CSSProperties,
  dark: oortCssVariables("dark") as React.CSSProperties,
};

const SWATCH_GROUND: Partial<Record<OortColorToken, string>> = {
  "text/on-action": "bg-action-primary",
  "icon/on-action": "bg-action-primary",
  "icon/on-color": "bg-accent-violet-tile",
};

const Swatch: React.FC<{ token: OortColorToken }> = ({ token }) => {
  const className = OORT_SWATCH_CLASS[token];
  const ground = SWATCH_GROUND[token];

  if (oortGroup(token) === "icon") {
    return (
      <div
        className={cn(
          "flex size-8 items-center justify-center rounded-md",
          ground,
        )}
      >
        <Shapes className={cn("size-4", className)} />
      </div>
    );
  }
  if (className.startsWith("text-")) {
    return (
      <div
        className={cn(
          "flex size-8 items-center justify-center rounded-md",
          ground,
        )}
      >
        <span className={cn("comet-body-s-accented", className)}>Aa</span>
      </div>
    );
  }
  if (className.startsWith("border-")) {
    return <div className={cn("size-8 rounded-md border-2", className)} />;
  }
  return (
    <div
      className={cn(
        "size-8 rounded-md border border-border-default",
        className,
      )}
    />
  );
};

const ModeCell: React.FC<{ token: OortColorToken; mode: OortMode }> = ({
  token,
  mode,
}) => (
  <div
    style={MODE_VARIABLES[mode]}
    className="flex min-w-0 items-center gap-3 bg-background-primary px-4 py-3"
  >
    <div className="flex size-8 shrink-0 items-center justify-center">
      <Swatch token={token} />
    </div>
    <div className="min-w-0">
      <div className="comet-code truncate text-text-primary">
        {OORT_SWATCH_CLASS[token]}
      </div>
      <div className="comet-body-xs truncate text-text-secondary">
        {oortHex(token, mode)} · {oortRef(token, mode)}
      </div>
    </div>
  </div>
);

const OortPage: React.FC = () => (
  <div className="min-h-screen bg-background-subtle px-6 py-8 text-text-primary">
    <div className="mx-auto flex max-w-screen-lg flex-col gap-8">
      <div className="flex flex-col gap-2">
        <h1 className="comet-title-l">Oort colors</h1>
        <p className="comet-body-s text-text-secondary">{OORT_COLOR_SOURCE}</p>
      </div>
      {GROUPS.map((group) => (
        <section key={group.id} className="flex flex-col gap-3">
          <h2 className="comet-title-s">{group.title}</h2>
          <div className="overflow-hidden rounded-md border border-border-default">
            <div className="grid grid-cols-3 border-b border-border-default bg-background-primary">
              <div className="comet-body-xs-accented px-4 py-2 text-text-secondary">
                Token
              </div>
              {MODES.map((mode) => (
                <div
                  key={mode.id}
                  className="comet-body-xs-accented px-4 py-2 text-text-secondary"
                >
                  {mode.title}
                </div>
              ))}
            </div>
            {OORT_COLOR_TOKENS.filter((t) => oortGroup(t) === group.id).map(
              (token) => (
                <div
                  key={token}
                  className="grid grid-cols-3 border-b border-border-default last:border-b-0"
                >
                  <div className="comet-body-s flex items-center bg-background-primary px-4 py-3">
                    {token}
                  </div>
                  {MODES.map((mode) => (
                    <ModeCell key={mode.id} token={token} mode={mode.id} />
                  ))}
                </div>
              ),
            )}
          </div>
        </section>
      ))}
    </div>
  </div>
);

export default OortPage;
