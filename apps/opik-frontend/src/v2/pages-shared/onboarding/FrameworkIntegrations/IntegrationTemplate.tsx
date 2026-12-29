import React from "react";
import CodeHighlighter from "@/shared/CodeHighlighter/CodeHighlighter";
import CodeBlockWithHeader from "@/shared/CodeBlockWithHeader/CodeBlockWithHeader";
import CodeSectionTitle from "@/shared/CodeSectionTitle/CodeSectionTitle";
import InstallOpikSection from "@/shared/InstallOpikSection/InstallOpikSection";
import useAppStore from "@/store/AppStore";
import { putConfigInCode } from "@/lib/formatCodeSnippets";
import { useIsPhone } from "@/hooks/useIsPhone";
import { INSTALL_OPIK_SECTION_TITLE } from "@/constants/shared";

type IntegrationTemplateProps = {
  apiKey?: string;
  code: string;
  withLineHighlights?: boolean;
  projectName?: string;
  installCommand?: string;
};

const IntegrationTemplate: React.FC<IntegrationTemplateProps> = ({
  apiKey,
  code,
  withLineHighlights,
  projectName,
  installCommand,
}) => {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { isPhonePortrait } = useIsPhone();

  const { code: codeWithConfig, lines } = putConfigInCode({
    code,
    workspaceName,
    apiKey,
    shouldMaskApiKey: true,
    withHighlight: withLineHighlights,
    projectName,
  });
  const { code: codeWithConfigToCopy } = putConfigInCode({
    code,
    workspaceName,
    apiKey,
    withHighlight: withLineHighlights,
    projectName,
  });

  const codeSection = (
    <CodeHighlighter
      data={codeWithConfig}
      copyData={codeWithConfigToCopy}
      highlightedLines={lines}
    />
  );

  const renderRunCodeSection = () => (
    <div>
      <CodeSectionTitle>
        2. Run the following code to get started
      </CodeSectionTitle>
      {isPhonePortrait ? (
        <CodeBlockWithHeader title="Python" copyText={codeWithConfigToCopy}>
          {codeSection}
        </CodeBlockWithHeader>
      ) : (
        codeSection
      )}
    </div>
  );

  return (
    <div className="flex flex-col gap-6 md:rounded-md md:border md:bg-background md:p-6">
      <InstallOpikSection
        title={INSTALL_OPIK_SECTION_TITLE}
        command={installCommand}
      />
      {renderRunCodeSection()}
    </div>
  );
};

export default IntegrationTemplate;
