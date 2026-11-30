import React from "react";
import { useUserApiKey } from "@/store/AppStore";
import CopyButton from "@/shared/CopyButton/CopyButton";

const VISIBLE_KEY_CHARS = 10;

const ApiKeyChip: React.FC = () => {
  const apiKey = useUserApiKey();

  if (!apiKey) return null;

  return (
    <div className="flex shrink-0 items-center overflow-hidden rounded-md border">
      <span className="comet-body-xs border-r bg-primary-foreground px-2 py-1 text-muted-slate">
        Your API key
      </span>
      <span className="px-2 py-1 font-code text-xs">
        {apiKey.slice(0, VISIBLE_KEY_CHARS)}…
      </span>
      <CopyButton
        text={apiKey}
        message="API key copied to clipboard"
        tooltipText="Copy the API key"
        size="icon-2xs"
        className="mr-1"
      />
    </div>
  );
};

export default ApiKeyChip;
