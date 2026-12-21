import { LLMMessageFormatImplementation } from "../../types";
import { detectBedrockFormat } from "./detector";
import { mapBedrockMessages } from "./mapper";

export const bedrockFormat: LLMMessageFormatImplementation = {
  name: "bedrock",
  detector: detectBedrockFormat,
  mapper: mapBedrockMessages,
};

export { detectBedrockFormat, mapBedrockMessages };
