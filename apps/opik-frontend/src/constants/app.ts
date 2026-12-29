// Written into the page by the opik-app-version plugin in vite.config.ts. Empty where the build has no version, as in
// development.
export const APP_VERSION =
  document.querySelector<HTMLMetaElement>('meta[name="app-version"]')
    ?.content ?? "";
