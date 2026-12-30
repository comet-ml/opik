import React from "react";
import { Button, ButtonProps } from "@/ui/button";
import { Copy } from "lucide-react";
import copy from "clipboard-copy";
import { useToast } from "@/ui/use-toast";
import useUserApiKey from "@/api/auth/useUserApiKey";

export type ApiKeyCopyButtonProps = {
  id?: string;
  className?: string;
  label?: string;
  onCopy?: () => void;
} & Pick<ButtonProps, "variant" | "size" | "disabled">;

const ApiKeyCopyButton: React.FunctionComponent<ApiKeyCopyButtonProps> = ({
  id = "copy-api-key-button",
  className,
  label = "Copy API key",
  variant = "outline",
  size = "sm",
  disabled,
  onCopy,
}) => {
  const { toast } = useToast();
  const apiKey = useUserApiKey();

  const handleCopy = () => {
    if (!apiKey) {
      return;
    }
    copy(apiKey);
    onCopy?.();
    toast({ description: "API key copied to clipboard", duration: 2000 });
  };

  if (!apiKey) {
    return null;
  }

  return (
    <Button
      variant={variant}
      size={size}
      onClick={handleCopy}
      className={className}
      disabled={disabled}
      id={id}
      data-fs-element="CopyApiKeyButton"
    >
      <Copy className="mr-1.5 size-3.5" />
      {label}
    </Button>
  );
};

export default ApiKeyCopyButton;
