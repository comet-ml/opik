import React from "react";
import CodeHighlighter from "@/shared/CodeHighlighter/CodeHighlighter";
import CodeBlockWithHeader from "@/shared/CodeBlockWithHeader/CodeBlockWithHeader";
import CodeSectionTitle from "@/shared/CodeSectionTitle/CodeSectionTitle";
import InstallOpikSection from "@/shared/InstallOpikSection/InstallOpikSection";
import useAppStore from "@/store/AppStore";
import { CODE_EXECUTOR_SERVICE_URL } from "@/api/api";
import CodeExecutor from "../CodeExecutor/CodeExecutor";
import { putConfigInCode } from "@/lib/formatCodeSnippets";
import { useIsPhone } from "@/hooks/useIsPhone";
import { INSTALL_OPIK_SECTION_TITLE } from "@/constants/shared";

type IntegrationTemplateProps = {
  apiKey?: string;
  code: string;
  executionUrl?: string;
  executionLogs?: string[];
  withLineHighlights?: boolean;
  onRunCodeCallback?: () => void;
  projectName?: string;
  installCommand?: string;
};

const IntegrationTemplate: React.FC<IntegrationTemplateProps> = ({
  apiKey,
  code,
  executionUrl,
  executionLogs = [],
  withLineHighlights,
  onRunCodeCallback,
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

  const canExecuteCode =
    executionUrl &&
    executionLogs.length &&
    apiKey &&
    Boolean(CODE_EXECUTOR_SERVICE_URL);

  const renderCodeSection = () => {
    if (canExecuteCode) {
      return (
        <CodeExecutor
          executionUrl={executionUrl}
          executionLogs={executionLogs}
          data={codeWithConfig}
          copyData={codeWithConfigToCopy}
          apiKey={apiKey}
          workspaceName={workspaceName}
          highlightedLines={lines}
          onRunCodeCallback={onRunCodeCallback}
        />
      );
    }

    return (
      <CodeHighlighter
        data={codeWithConfig}
        copyData={codeWithConfigToCopy}
        highlightedLines={lines}
      />
    );
  };

  const renderRunCodeSection = () => (
    <div>
      <CodeSectionTitle>
        2. Run the following code to get started
      </CodeSectionTitle>
      {isPhonePortrait ? (
        <CodeBlockWithHeader
          title="Python"
          copyText={canExecuteCode ? undefined : codeWithConfigToCopy}
        >
          {renderCodeSection()}
        </CodeBlockWithHeader>
      ) : (
        renderCodeSection()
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
