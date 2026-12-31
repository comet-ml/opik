import React from "react";
import { useNewDesign } from "@/contexts/new-design";
import { newDesignHotkeyClass } from "@/ui/hotkey-display-new-design";

interface KeyboardBadgeProps {
  children: React.ReactNode;
}

const KeyboardBadge: React.FC<KeyboardBadgeProps> = ({ children }) => {
  const isNewDesign = useNewDesign();

  return (
    <kbd
      className={
        isNewDesign
          ? newDesignHotkeyClass
          : "inline-flex items-center justify-center rounded border px-1.5 py-0.5 text-xs font-medium"
      }
    >
      {children}
    </kbd>
  );
};

export default KeyboardBadge;
