import React from "react";
import copy from "clipboard-copy";
import { Copy } from "lucide-react";
import claudeCodeLogo from "/images/integrations/claude_code.svg";
import codexLogo from "/images/integrations/codex.svg";
import cursorLogo from "/images/integrations/cursor.svg";
import {
  ButtonWithDropdown,
  ButtonWithDropdownContent,
  ButtonWithDropdownItem,
  ButtonWithDropdownSeparator,
  ButtonWithDropdownTrigger,
} from "@/ui/button-with-dropdown";
import { useToast } from "@/ui/use-toast";
import { OpikEvent } from "@/lib/analytics/tracking";
import { useTrackOnboardingEvent } from "./useOnboardingFlow";

type AgentDeeplink = {
  action: string;
  agent: string;
  label: string;
  logo: string;
  href: (prompt: string) => string;
};

const CLAUDE_DESKTOP: AgentDeeplink = {
  action: "open_claude_desktop",
  agent: "Claude",
  label: "Open in Claude",
  logo: claudeCodeLogo,
  href: (prompt) => `claude://code/new?q=${encodeURIComponent(prompt)}`,
};

const OTHER_AGENTS: AgentDeeplink[] = [
  {
    action: "open_claude_code",
    agent: "Claude Code",
    label: "Open in Claude Code (terminal)",
    logo: claudeCodeLogo,
    href: (prompt) => `claude-cli://open?q=${encodeURIComponent(prompt)}`,
  },
  {
    action: "open_cursor",
    agent: "Cursor",
    label: "Open in Cursor",
    logo: cursorLogo,
    href: (prompt) =>
      `cursor://anysphere.cursor-deeplink/prompt?text=${encodeURIComponent(
        prompt,
      )}`,
  },
  {
    action: "open_codex",
    agent: "Codex",
    label: "Open in Codex",
    logo: codexLogo,
    href: (prompt) => `codex://new?prompt=${encodeURIComponent(prompt)}`,
  },
];

type OpenPromptButtonProps = {
  prompt: string;
  integration?: string;
  onAction?: () => void;
};

const OpenPromptButton: React.FC<OpenPromptButtonProps> = ({
  prompt,
  integration,
  onAction,
}) => {
  const { toast } = useToast();
  const trackOnboardingEvent = useTrackOnboardingEvent();

  // An app link fails silently when the app is not installed or has not
  // registered its handler yet, so the prompt always lands on the clipboard too.
  const handleOpen = ({ action, agent, href }: AgentDeeplink) => {
    copy(prompt);
    onAction?.();
    trackOnboardingEvent(OpikEvent.ONBOARDING_PROMPT_ACTION, {
      action,
      integration,
    });
    toast({
      title: `Opening ${agent}…`,
      description:
        "The prompt is also in your clipboard. If nothing opens, paste it into your coding agent.",
    });
    window.location.href = href(prompt);
  };

  const handleCopy = () => {
    copy(prompt);
    onAction?.();
    trackOnboardingEvent(OpikEvent.ONBOARDING_PROMPT_ACTION, {
      action: "copy_menu",
      integration,
    });
    toast({ description: "Prompt copied to clipboard" });
  };

  return (
    <ButtonWithDropdown>
      <ButtonWithDropdownTrigger
        variant="outline"
        size="xs"
        triggerClassName="-ml-px w-7 px-0"
        onPrimaryClick={() => handleOpen(CLAUDE_DESKTOP)}
      >
        <img src={CLAUDE_DESKTOP.logo} alt="" className="mr-1.5 size-3.5" />
        {CLAUDE_DESKTOP.label}
      </ButtonWithDropdownTrigger>
      <ButtonWithDropdownContent align="end">
        {OTHER_AGENTS.map((agent) => (
          <ButtonWithDropdownItem
            key={agent.action}
            onSelect={() => handleOpen(agent)}
          >
            <img src={agent.logo} alt="" className="mr-2 size-4" />
            {agent.label}
          </ButtonWithDropdownItem>
        ))}
        <ButtonWithDropdownSeparator />
        <ButtonWithDropdownItem onSelect={handleCopy}>
          <Copy className="mr-2 size-4" />
          Copy prompt
        </ButtonWithDropdownItem>
      </ButtonWithDropdownContent>
    </ButtonWithDropdown>
  );
};

export default OpenPromptButton;
