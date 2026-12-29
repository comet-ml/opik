import React from "react";
import { useIsPhone } from "@/hooks/useIsPhone";
import CodeSectionTitle from "@/shared/CodeSectionTitle/CodeSectionTitle";
import CodeBlockWithHeader from "@/shared/CodeBlockWithHeader/CodeBlockWithHeader";
import CodeHighlighter from "@/shared/CodeHighlighter/CodeHighlighter";
import { PIP_INSTALL_OPIK_COMMAND } from "@/constants/shared";

type InstallOpikSectionProps = {
  title: string;
  command?: string;
};

const InstallOpikSection: React.FC<InstallOpikSectionProps> = ({
  title,
  command = PIP_INSTALL_OPIK_COMMAND,
}) => {
  const { isPhonePortrait } = useIsPhone();

  return (
    <div>
      <CodeSectionTitle>{title}</CodeSectionTitle>
      {isPhonePortrait ? (
        <CodeBlockWithHeader title="Terminal" copyText={command}>
          <CodeHighlighter data={command} />
        </CodeBlockWithHeader>
      ) : (
        <div className="min-h-7">
          <CodeHighlighter data={command} />
        </div>
      )}
    </div>
  );
};

export default InstallOpikSection;
