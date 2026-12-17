import isArray from "lodash/isArray";
import isString from "lodash/isString";
import { DatasetItem } from "@/types/datasets";
import { mapAndCombineMessages } from "@/shared/PrettyLLMMessage/llmMessages";

export type PartitionedMessageFields = {
  messageData: DatasetItem["data"];
  remainingData: DatasetItem["data"];
  // A conversation left in the remaining data would take over its pretty view and hide the other columns.
  remainingHasMessages: boolean;
};

/**
 * Splits selected dataset columns into the ones that render as a conversation
 * and the ones that do not.
 *
 * Detection runs per key rather than over the whole object: a selection can mix
 * a conversation with plain scalar columns, and passing the whole object to the
 * messages viewer would render only the conversation and silently drop the rest.
 * The viewer maps one format at a time, so a conversation column it can't render
 * together with the ones already taken stays in the remaining data. A text
 * column stays data even when its key reads as a request, like a `contents`
 * column that would otherwise pass for a plain text Gemini request.
 */
export const partitionMessageFields = (
  data: DatasetItem["data"] | undefined,
): PartitionedMessageFields => {
  const messageData: Record<string, unknown> = {};
  const remainingData: Record<string, unknown> = {};

  const isText = (value: unknown) =>
    isString(value) || (isArray(value) && value.every(isString));
  const messageCount = (fields: Record<string, unknown>) =>
    mapAndCombineMessages(fields, undefined).messages.length;
  let renderedCount = 0;
  let remainingHasMessages = false;

  Object.entries(data ?? {}).forEach(([key, value]) => {
    const ownCount = isText(value) ? 0 : messageCount({ [key]: value });
    const combinedCount =
      ownCount > 0 ? messageCount({ ...messageData, [key]: value }) : 0;

    if (ownCount > 0 && combinedCount >= renderedCount + ownCount) {
      messageData[key] = value;
      renderedCount = combinedCount;
    } else {
      remainingData[key] = value;
      remainingHasMessages ||= ownCount > 0;
    }
  });

  return { messageData, remainingData, remainingHasMessages };
};
