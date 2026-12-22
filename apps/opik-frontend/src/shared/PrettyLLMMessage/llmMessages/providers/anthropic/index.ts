import { LLMMessageFormatImplementation } from "../../types";
import { detectAnthropicFormat } from "./detector";
import { mapAnthropicMessages } from "./mapper";

export const anthropicFormat: LLMMessageFormatImplementation = {
  name: "anthropic",
  detector: detectAnthropicFormat,
  mapper: mapAnthropicMessages,
};

export { detectAnthropicFormat, mapAnthropicMessages };
