interface MethodParameterInfo {
  name: string;
  type: string;
  optional: boolean;
}

// Comments and strings are matched whole, so brackets and commas inside them don't count
const PYTHON_TOKEN_REGEX =
  /#[^\n]*|"""[\s\S]*?"""|'''[\s\S]*?'''|"(?:\\[\s\S]|[^"\\\n])*"|'(?:\\[\s\S]|[^'\\\n])*'|[\s\S]/g;
const OPENING_BRACKETS = ["(", "[", "{"];
const CLOSING_BRACKETS = [")", "]", "}"];

// Matches a method definition up to and including its opening parenthesis
export const createMethodRegex = (methodName: string) =>
  new RegExp(`def\\s+${methodName}\\s*(?:\\[\\w+\\]\\s*)?\\(`);

export const findClosingBracket = (code: string, openIndex: number): number => {
  let bracketLevel = 0;

  for (const { 0: token, index } of code
    .slice(openIndex)
    .matchAll(PYTHON_TOKEN_REGEX)) {
    if (OPENING_BRACKETS.includes(token)) bracketLevel++;
    if (CLOSING_BRACKETS.includes(token) && --bracketLevel === 0) {
      return openIndex + index;
    }
  }

  return -1;
};

export const splitWithBracketPreservation = (input: string): string[] => {
  const result: string[] = [];
  let current = "";
  let bracketLevel = 0;

  for (const [token] of input.matchAll(PYTHON_TOKEN_REGEX)) {
    if (token.startsWith("#")) continue;

    if (OPENING_BRACKETS.includes(token)) {
      bracketLevel++;
    } else if (CLOSING_BRACKETS.includes(token)) {
      bracketLevel--;
    }

    if (token === "," && bracketLevel === 0) {
      // Comma outside of brackets - split point
      result.push(current.trim());
      current = "";
    } else {
      current += token;
    }
  }

  // Add the last segment
  if (current.trim()) {
    result.push(current.trim());
  }

  return result;
};

export const parsePythonMethodParameters = (
  code: string,
  methodName: string,
): MethodParameterInfo[] => {
  const methodMatch = createMethodRegex(methodName).exec(code);
  const openIndex = methodMatch
    ? methodMatch.index + methodMatch[0].length - 1
    : -1;
  const closeIndex = methodMatch ? findClosingBracket(code, openIndex) : -1;
  if (closeIndex === -1) {
    throw new Error(`Method ${methodName} not found`);
  }

  // Extract parameters string
  const paramsString = code.slice(openIndex + 1, closeIndex);

  // Parse parameters
  return (
    splitWithBracketPreservation(paramsString)
      .map((param) => param.trim())
      .filter((param) => param && param !== "self")
      // Exclude parameters starting with * or **
      .filter((param) => !param.startsWith("*"))
      .map((param) => {
        // Split into potential name, type, and default value parts
        const parts = param.split(":");

        // Handle name part with potential default value
        const namePart = parts[0].trim();

        // Determine if optional (has default value)
        let isOptional = namePart.includes("=");

        // Extract clean parameter name
        const name = isOptional ? namePart.split("=")[0].trim() : namePart;

        // Determine type
        let type = "any";
        if (parts.length > 1) {
          // If type part exists, extract it
          let typePart = parts[1].trim();

          isOptional = isOptional || typePart.includes("=");

          // Remove default value from type if exists
          typePart = typePart.split("=")[0].trim();

          type = typePart || "any";
        }

        return {
          name,
          type,
          optional: isOptional,
        };
      })
  );
};
