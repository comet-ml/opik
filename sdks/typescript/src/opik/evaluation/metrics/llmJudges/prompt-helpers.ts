/**
 * Escapes caller-provided wrapper-closing tags so caller content cannot close
 * the data wrapper and inject instructions into the judge prompt. The rest of
 * the value is passed through verbatim so the judged content is unchanged.
 */
const WRAPPER_CLOSE_TAG_PATTERN =
  /<\/(opik_(?:input|context|output|solution))\s*>/gi;

export function escapePromptData(value: string): string {
  return value.replace(WRAPPER_CLOSE_TAG_PATTERN, "&lt;/$1&gt;");
}

/**
 * Replaces `{name}` placeholders in a single pass.
 *
 * A single pass keeps caller values from being treated as template text: an
 * input containing `{output}` stays literal, and a function replacer prevents
 * `$&`-style replacement patterns from being expanded.
 */
export function fillPromptTemplate(
  template: string,
  values: Readonly<Record<string, string>>,
): string {
  return template.replace(/\{(\w+)\}/g, (match, key: string) => {
    const value = values[key];
    return value === undefined ? match : value;
  });
}
