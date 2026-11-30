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

const claudeDeeplink = (prompt: string) =>
  `claude-cli://open?q=${encodeURIComponent(prompt)}`;

const OTHER_AGENT_DEEPLINKS = [
  {
    label: "Open in Cursor",
    logo: cursorLogo,
    href: (prompt: string) =>
      `cursor://anysphere.cursor-deeplink/prompt?text=${encodeURIComponent(
        prompt,
      )}`,
  },
  {
    label: "Open in Codex",
    logo: codexLogo,
    href: (prompt: string) =>
      `codex://new?prompt=${encodeURIComponent(prompt)}`,
  },
];

type OpenPromptButtonProps = {
  prompt: string;
};

const OpenPromptButton: React.FC<OpenPromptButtonProps> = ({ prompt }) => {
  const { toast } = useToast();

  const handleCopy = () => {
    copy(prompt);
    toast({ description: "Prompt copied to clipboard" });
  };

  return (
    <ButtonWithDropdown>
      <ButtonWithDropdownTrigger
        variant="outline"
        size="xs"
        triggerClassName="-ml-px w-7 px-0"
        onPrimaryClick={() => {
          window.location.href = claudeDeeplink(prompt);
        }}
      >
        <img src={claudeCodeLogo} alt="" className="mr-1.5 size-3.5" />
        Open in Claude
      </ButtonWithDropdownTrigger>
      <ButtonWithDropdownContent align="end">
        {OTHER_AGENT_DEEPLINKS.map(({ label, logo, href }) => (
          <ButtonWithDropdownItem key={label} asChild>
            <a href={href(prompt)}>
              <img src={logo} alt="" className="mr-2 size-4" />
              {label}
            </a>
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
