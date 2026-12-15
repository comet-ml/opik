import isString from "lodash/isString";

const BASE_URL = import.meta.env.VITE_BASE_COMET_URL || "/";
const FROM_PARAM = "?from=llm";

export const isProduction = () => {
  return Boolean(window.environmentVariablesOverwrite?.PRODUCTION);
};

export const isOnPremise = () => {
  return Boolean(window.environmentVariablesOverwrite?.ON_PREMISE);
};

export const buildUrl = (
  path: string,
  workspaceName?: string,
  search: string = "",
) => {
  const workspaceNameParameter = workspaceName
    ? `&from_workspace_name=${workspaceName}`
    : "";

  return `${BASE_URL}${path}${FROM_PARAM}${workspaceNameParameter}${search}`;
};

// The Comet logout response may carry the identity provider logout URL to continue to.
export const getLogoutRedirectUrl = (data: unknown): string | undefined => {
  const url = (data as { logoutRedirectUrl?: unknown } | null | undefined)
    ?.logoutRedirectUrl;

  return isString(url) && url ? url : undefined;
};

export const loadScript = (url: string) => {
  return new Promise<void>((resolve, reject) => {
    const script = document.createElement("script");
    script.src = url;
    script.async = true;
    script.addEventListener("load", () => {
      resolve();
    });
    script.addEventListener("error", () => {
      reject(new Error(`Failed to load script: ${url}`));
    });
    document.body.appendChild(script);
  });
};
