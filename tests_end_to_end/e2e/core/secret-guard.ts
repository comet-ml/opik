const SECRET_ENV_NAME = /(_API_KEY|_SECRET|_TOKEN|_PASSWORD)$/;
const MIN_SECRET_LENGTH = 16;

/**
 * Throws before a real secret from the environment is typed into the UI.
 *
 * Playwright and Allure record every `fill()` value in their reports in plain
 * text, and CI uploads those reports as artifacts of a public repo, so a typed
 * key would be published. Seed keys through `core/provider-keys.ts` and type
 * only placeholders.
 */
export function refuseRealSecret(value: string | undefined, field: string): void {
  if (!value || value.length < MIN_SECRET_LENGTH) return;
  const source = Object.entries(process.env).find(
    ([name, secret]) => SECRET_ENV_NAME.test(name) && secret === value,
  );
  if (source) {
    throw new Error(
      `Refusing to type ${source[0]} into "${field}": reports would record it in plain text. ` +
        'Create the key through core/provider-keys.ts instead.',
    );
  }
}
