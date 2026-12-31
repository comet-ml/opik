import postcss from "postcss";
import tailwindcss, { Config } from "tailwindcss";

// A variable path keeps tsc from pulling the untyped Tailwind config into the
// src project, which it has never type-checked.
const TAILWIND_CONFIG = "../../tailwind.config";

export const loadTailwindConfig = async (): Promise<Config> =>
  (await import(/* @vite-ignore */ TAILWIND_CONFIG)).default;

export const compileTailwind = async (config: Config, classes: string[]) => {
  const content = [{ raw: classes.join(" "), extension: "html" }];
  const { root } = await postcss([tailwindcss({ ...config, content })]).process(
    "@tailwind utilities;",
    { from: undefined },
  );
  const compiled: Record<string, string> = {};
  root.walkRules((rule) => {
    const [, className] = rule.selector.match(/^\.([\w\\/-]+)/) ?? [];
    if (className) compiled[className.replaceAll("\\", "")] = rule.toString();
  });
  return compiled;
};
