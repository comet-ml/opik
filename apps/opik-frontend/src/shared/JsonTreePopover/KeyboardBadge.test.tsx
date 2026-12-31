import React from "react";
import { render, screen } from "@testing-library/react";
import { expect, it } from "vitest";

import { NewDesignContext } from "@/contexts/new-design";
import { newDesignHotkeyClass } from "@/ui/hotkey-display-new-design";
import KeyboardBadge from "./KeyboardBadge";

it.each([
  [
    "off",
    "inline-flex items-center justify-center rounded border px-1.5 py-0.5 text-xs font-medium",
  ],
  ["on", newDesignHotkeyClass],
])("draws the key with the new design %s", (state, className) => {
  render(
    <NewDesignContext.Provider value={state === "on"}>
      <KeyboardBadge>Esc</KeyboardBadge>
    </NewDesignContext.Provider>,
  );
  const key = screen.getByText("Esc");
  expect(key.tagName).toBe("KBD");
  expect(key.className).toBe(className);
});
