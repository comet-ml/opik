import React, { useState } from "react";
import copy from "clipboard-copy";
import { Check, Copy } from "lucide-react";
import claudeCodeLogo from "/images/integrations/claude_code.svg";
import codexLogo from "/images/integrations/codex.svg";
import cursorLogo from "/images/integrations/cursor.svg";
import {
  ButtonWithDropdown,
  ButtonWithDropdownContent,
  ButtonWithDropdownItem,
  ButtonWithDropdownTrigger,
} from "@/ui/button-with-dropdown";

const AGENT_DEEPLINKS = [
  {
    label: "Open in Cursor",
    logo: cursorLogo,
    href: (prompt: string) =>
      `cursor://anysphere.cursor-deeplink/prompt?text=${encodeURIComponent(
        prompt,
      )}`,
  },
  {
    label: "Open in Claude Code",
    logo: claudeCodeLogo,
    href: (prompt: string) =>
      `claude-cli://open?q=${encodeURIComponent(prompt)}`,
  },
  {
    label: "Open in Codex",
    logo: codexLogo,
    href: (prompt: string) =>
      `codex://new?prompt=${encodeURIComponent(prompt)}`,
  },
];

type CopyPromptButtonProps = {
  prompt: string;
};

const CopyPromptButton: React.FC<CopyPromptButtonProps> = ({ prompt }) => {
  const [copied, setCopied] = useState(false);

  const handleCopy = () => {
    copy(prompt);
    setCopied(true);
    setTimeout(() => setCopied(false), 1500);
  };

  return (
    <ButtonWithDropdown>
      <ButtonWithDropdownTrigger
        variant="outline"
        size="sm"
        onPrimaryClick={handleCopy}
      >
        {copied ? (
          <Check className="mr-1.5 size-3.5 text-primary" />
        ) : (
          <Copy className="mr-1.5 size-3.5" />
        )}
        {copied ? "Copied" : "Copy prompt"}
      </ButtonWithDropdownTrigger>
      <ButtonWithDropdownContent align="end">
        {AGENT_DEEPLINKS.map(({ label, logo, href }) => (
          <ButtonWithDropdownItem key={label} asChild>
            <a href={href(prompt)}>
              <img src={logo} alt="" className="mr-2 size-4" />
              {label}
            </a>
          </ButtonWithDropdownItem>
        ))}
      </ButtonWithDropdownContent>
    </ButtonWithDropdown>
  );
};

export default CopyPromptButton;
