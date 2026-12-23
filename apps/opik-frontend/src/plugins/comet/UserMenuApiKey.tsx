import copy from "clipboard-copy";
import { Copy, Settings2 } from "lucide-react";
import { useToast } from "@/ui/use-toast";
import { maskAPIKey } from "@/lib/utils";
import useUserApiKey from "@/api/auth/useUserApiKey";
import { buildUrl } from "./utils";

type UserMenuApiKeyProps = {
  workspaceName: string;
};

// Rendered inside the API Key submenu, so the key is only loaded once the submenu opens.
const UserMenuApiKey = ({ workspaceName }: UserMenuApiKeyProps) => {
  const { toast } = useToast();
  const apiKey = useUserApiKey();

  return (
    <div className="flex h-10 items-center justify-between gap-2 px-4">
      <span className="comet-body-s truncate text-foreground">
        {maskAPIKey(apiKey)}
      </span>
      <div className="flex shrink-0 items-center gap-1 text-light-slate">
        <button
          className="cursor-pointer rounded p-0.5 hover:text-foreground disabled:cursor-default disabled:opacity-50"
          disabled={!apiKey}
          aria-label="Copy API key"
          onClick={() => {
            copy(apiKey);
            toast({
              description: "Successfully copied API Key",
            });
          }}
        >
          <Copy className="size-3.5" />
        </button>
        <div className="mx-0.5 h-3.5 w-px bg-border" />
        <a
          className="cursor-pointer rounded p-0.5 hover:text-foreground"
          href={buildUrl("account-settings/apiKeys", workspaceName)}
        >
          <Settings2 className="size-3.5" />
        </a>
      </div>
    </div>
  );
};

export default UserMenuApiKey;
