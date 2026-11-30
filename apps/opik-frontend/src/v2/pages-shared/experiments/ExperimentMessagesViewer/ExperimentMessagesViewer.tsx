import React, { useCallback, useMemo } from "react";
import isEmpty from "lodash/isEmpty";
import { FoldVertical, UnfoldVertical } from "lucide-react";

import PrettyLLMMessage from "@/shared/PrettyLLMMessage";
import {
  LLMBlockDescriptor,
  LLMMapperResult,
  LLMMessageDescriptor,
  mapAndCombineMessages,
} from "@/shared/PrettyLLMMessage/llmMessages";
import { useLLMMessagesExpandAll } from "@/shared/SyntaxHighlighter/hooks/useSyntaxHighlighterHooks";
import { Button } from "@/ui/button";
import { Tooltip, TooltipContent, TooltipTrigger } from "@/ui/tooltip";

type ExperimentMessagesViewerProps = {
  input?: unknown;
  output?: unknown;
  actions?: React.ReactNode;
  hiddenOutputKeys?: string[];
};

function renderBlock(descriptor: LLMBlockDescriptor, key: string) {
  const Component = descriptor.component as React.ComponentType<
    typeof descriptor.props
  >;
  return <Component key={key} {...descriptor.props} />;
}

type MessagesListProps = LLMMapperResult & {
  actions?: React.ReactNode;
  hiddenOutputKeys?: string[];
};

const MessagesList: React.FunctionComponent<MessagesListProps> = ({
  messages,
  usage,
  actions,
  hiddenOutputKeys,
}) => {
  const allMessageIds = useMemo(() => messages.map((m) => m.id), [messages]);

  // Not persisted: a stored choice would carry one row's collapsed state into
  // every other row, hiding the content of short conversations.
  const {
    isAllExpanded,
    expandedMessages,
    handleToggleAll,
    handleValueChange,
  } = useLLMMessagesExpandAll(allMessageIds);

  const renderMessage = useCallback(
    (message: LLMMessageDescriptor) => (
      <PrettyLLMMessage.Root key={message.id} value={message.id}>
        <PrettyLLMMessage.Header role={message.role} label={message.label} />
        <PrettyLLMMessage.Content>
          {message.blocks.map((block, idx) =>
            renderBlock(block, `${message.id}-block-${idx}`),
          )}
          {message.finishReason && (
            <PrettyLLMMessage.FinishReason
              finishReason={message.finishReason}
            />
          )}
        </PrettyLLMMessage.Content>
      </PrettyLLMMessage.Root>
    ),
    [],
  );

  return (
    <div className="flex flex-col">
      <div className="flex justify-end gap-1 pb-1">
        {actions}
        <Tooltip>
          <TooltipTrigger asChild>
            <Button onClick={handleToggleAll} variant="outline" size="icon-2xs">
              {isAllExpanded ? <FoldVertical /> : <UnfoldVertical />}
            </Button>
          </TooltipTrigger>
          <TooltipContent side="bottom">
            {isAllExpanded ? "Collapse all" : "Expand all"}
          </TooltipContent>
        </Tooltip>
      </div>

      <PrettyLLMMessage.Container
        type="multiple"
        value={expandedMessages}
        onValueChange={handleValueChange}
        className="space-y-1"
      >
        {messages.map((message) => renderMessage(message))}
      </PrettyLLMMessage.Container>

      {usage && (
        <div className="mt-3">
          <PrettyLLMMessage.Usage usage={usage} />
        </div>
      )}

      {/* Every text part sits in its own element: a page translator wraps bare
          text nodes, which breaks React's reconciliation of the dynamic list. */}
      {!isEmpty(hiddenOutputKeys) && (
        <div className="comet-body-xs mt-3 text-light-slate">
          <span>Also in the output, not shown here: </span>
          {hiddenOutputKeys?.map((key, idx) => (
            <span key={key}>
              {idx > 0 && <span>, </span>}
              <code>{key}</code>
            </span>
          ))}
          <span>. Use the raw view to see them.</span>
        </div>
      )}
    </div>
  );
};

const ExperimentMessagesViewer: React.FunctionComponent<
  ExperimentMessagesViewerProps
> = ({ input, output, actions, hiddenOutputKeys }) => {
  const { messages, usage } = useMemo(
    () => mapAndCombineMessages(input, output),
    [input, output],
  );

  // The expand default is taken from the message count on mount, so remount
  // when it changes, e.g. when the full payload replaces the truncated one.
  // Callers also key this viewer by row.
  return (
    <MessagesList
      key={messages.length}
      messages={messages}
      usage={usage}
      actions={actions}
      hiddenOutputKeys={hiddenOutputKeys}
    />
  );
};

export default ExperimentMessagesViewer;
