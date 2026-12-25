import { z } from "zod";
import capitalize from "lodash/capitalize";
import uniq from "lodash/uniq";

import {
  AUTH_SECRET_SENTINEL,
  AUTH_SEND_AS_VALUES,
  BEDROCK_API_VALUES,
  OPENAI_PIPELINE_MODE_VALUES,
  OpenAiPipelineMode,
  PROVIDER_TYPE,
} from "@/types/providers";
import {
  AUTH_MODE_VALUES,
  AUTH_TYPE_VALUES,
  PROVIDERS_WITH_HEADERS,
  supportsProviderHeaders,
} from "./customProviderConfig";

export type { OpenAiPipelineMode };
export {
  OPENAI_PIPELINE_MODE_VALUES,
  PROVIDERS_WITH_HEADERS,
  supportsProviderHeaders,
};

export {
  DEFAULT_OPENAI_PIPELINE_MODE,
  normalizeOpenAiPipelineMode,
} from "@/lib/provider";

// Built-in providers take the key from the API key field; a custom header with one of these
// names would override it and surface as a confusing auth error.
const BUILT_IN_PROVIDER_RESERVED_HEADERS = ["authorization", "api-key"];

const headersArraySchema = z
  .array(
    z.object({
      key: z.string(),
      value: z.string(),
      id: z.string(),
    }),
  )
  .optional();

// Mirrors the backend's header rules for the map the dialog sends: keys are trimmed and fully
// empty rows dropped, so a value needs a name, any value (empty included) is accepted, and names
// must differ in more than case, as HTTP compares them ignoring it.
const validateHeaders = (
  headers: Array<{ key: string; value: string }> | undefined,
  ctx: z.RefinementCtx,
  reservedKeys: string[] = [],
) => {
  if (!headers) return;

  const headerKeys = new Set<string>();

  headers.forEach((header, index) => {
    const key = header.key.trim().toLowerCase();

    if (!key) {
      if (header.value.trim().length > 0) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          message: "Header key is required",
          path: ["headers", index, "key"],
        });
      }
      return;
    }

    if (reservedKeys.includes(key)) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        message: "Use the API key field instead of this header",
        path: ["headers", index, "key"],
      });
    } else if (headerKeys.has(key)) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        message: "Header key must be unique, ignoring case",
        path: ["headers", index, "key"],
      });
    } else {
      headerKeys.add(key);
    }
  });
};

export const CloudAIProviderDetailsFormSchema = z
  .object({
    provider: z.enum(
      Object.values(PROVIDER_TYPE).filter(
        (v) =>
          v !== PROVIDER_TYPE.VERTEX_AI &&
          v !== PROVIDER_TYPE.CUSTOM &&
          v !== PROVIDER_TYPE.BEDROCK &&
          v !== PROVIDER_TYPE.OLLAMA,
      ) as [string, ...string[]],
      {
        message: "Provider is required",
      },
    ),
    composedProviderType: z.string(),
    apiKey: z
      .string({
        error: "API key is required",
      })
      .min(1, { message: "API key is required" }),
    // OpenAI-only: which pipeline the backend routes the request through. Schema-level optional
    // because non-OpenAI cloud providers ignore it. The dialog defaults to chat_completions_api.
    openaiPipelineMode: z.enum(OPENAI_PIPELINE_MODE_VALUES).optional(),
    // Only offered (and sent) for PROVIDERS_WITH_HEADERS; ignored for other cloud providers.
    headers: headersArraySchema,
  })
  .superRefine((data, ctx) => {
    if (supportsProviderHeaders(data.provider)) {
      validateHeaders(data.headers, ctx, BUILT_IN_PROVIDER_RESERVED_HEADERS);
    }
  });

export const VertexAIProviderDetailsFormSchema = z.object({
  provider: z.enum([PROVIDER_TYPE.VERTEX_AI], {
    message: "Provider is required",
  }),
  composedProviderType: z.string(),
  apiKey: z
    .string({
      error: "API key is required",
    })
    .min(1, { message: "API key is required" }),
  location: z.string(),
});

export type StoredProviderCredentials = {
  base_url?: string;
  api_key?: string;
  headers?: Record<string, string>;
};

// The provider list sends the string "null" for a provider saved without a key.
const hasStoredApiKey = ({ api_key }: StoredProviderCredentials) =>
  Boolean(api_key) && api_key !== "null";

// The shape of a value the backend returns masked: asterisks only, or past 12 characters,
// asterisks between the first and last 3.
const isMaskedValue = (value: string) => {
  const middle = value.length > 12 ? value.slice(3, -3) : value;
  return middle.length > 0 && /^\*+$/.test(middle);
};

// The backend keeps a masked value only for the header it was read from and the same URL.
const validateMaskedHeaders = (
  headers: Array<{ key: string; value: string }> | undefined,
  ctx: z.RefinementCtx,
  storedHeaders: Record<string, string> | undefined,
  urlChanged: boolean,
) => {
  headers?.forEach((header, index) => {
    if (!isMaskedValue(header.value)) return;
    const message = urlChanged
      ? "Enter this value again to change the URL"
      : storedHeaders?.[header.key.trim()] !== header.value
        ? "Enter this value again, it was saved under another name"
        : undefined;
    if (message) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        message,
        path: ["headers", index, "value"],
      });
    }
  });
};

export const createCustomProviderDetailsFormSchema = (
  existingProviderNames?: string[],
  storedProvider?: StoredProviderCredentials,
) =>
  z
    .object({
      provider: z.enum(
        [PROVIDER_TYPE.CUSTOM, PROVIDER_TYPE.BEDROCK, PROVIDER_TYPE.OLLAMA],
        {
          message: "Provider is required",
        },
      ),
      composedProviderType: z.string(),
      id: z.string().optional(),
      providerName: z.string().optional(),
      apiKey: z.string(),
      url: z.string().url(),
      bedrockApi: z.enum(BEDROCK_API_VALUES).optional(),
      models: z
        .string()
        .min(1, { message: "Models list is required" })
        .refine(
          (models) => {
            const modelsArray = models.split(",").map((m) => m.trim());

            return modelsArray.length === uniq(modelsArray).length;
          },
          { message: "All model names should be unique" },
        ),
      headers: headersArraySchema,
      queryParams: z
        .array(
          z.object({
            key: z.string(),
            value: z.string(),
            id: z.string(),
          }),
        )
        .optional(),
      authHeaderName: z.string().max(150).optional(),
      suppressDefaultAuth: z.boolean().optional(),
      authMode: z.enum(AUTH_MODE_VALUES).optional(),
      authType: z.enum(AUTH_TYPE_VALUES).optional(),
      authTokenUrl: z.string().optional(),
      authSendAs: z.enum(AUTH_SEND_AS_VALUES).optional(),
      authCredentials: z
        .array(
          z.object({
            // maxes mirror the backend's @Size(max = 250 / 2000) on Credential
            key: z.string().max(250),
            value: z.string().max(2000),
            secret: z.boolean(),
            saved: z.boolean(),
            id: z.string(),
          }),
        )
        .optional(),
      authTokenField: z.string().max(250).optional(),
      authExpiresField: z.string().max(250).optional(),
      authFallbackTtl: z.string().optional(),
    })
    .superRefine((data, ctx) => {
      // Token-auth mode requirements: field-level rules stay optional because static mode is the
      // default and none of these apply there.
      if (data.authMode === "token") {
        const tokenUrl = (data.authTokenUrl ?? "").trim();
        if (!tokenUrl || !z.string().url().safeParse(tokenUrl).success) {
          ctx.addIssue({
            code: z.ZodIssueCode.custom,
            message: "Token URL must be a valid URL",
            path: ["authTokenUrl"],
          });
        } else if (!/^https?:\/\//i.test(tokenUrl)) {
          ctx.addIssue({
            code: z.ZodIssueCode.custom,
            message: "Token URL must use http or https",
            path: ["authTokenUrl"],
          });
        }

        const credentials = data.authCredentials ?? [];
        if (!credentials.some((entry) => entry.key.trim().length > 0)) {
          ctx.addIssue({
            code: z.ZodIssueCode.custom,
            message: "At least one credential is required",
            path: ["authTokenUrl"],
          });
        }

        const credentialKeys: string[] = [];
        credentials.forEach((entry, index) => {
          const hasKey = entry.key.trim().length > 0;
          if (!hasKey && entry.value.trim().length > 0) {
            ctx.addIssue({
              code: z.ZodIssueCode.custom,
              message: "Credential key is required",
              path: ["authCredentials", index, "key"],
            });
          }
          if (hasKey) {
            const trimmedKey = entry.key.trim();
            if (credentialKeys.includes(trimmedKey)) {
              ctx.addIssue({
                code: z.ZodIssueCode.custom,
                message: "Credential key must be unique",
                path: ["authCredentials", index, "key"],
              });
            } else {
              credentialKeys.push(trimmedKey);
            }
          }
          // service-account rows have fixed keys, so only their values can be missing
          if (
            data.authType === "service_account" &&
            entry.value.trim().length === 0
          ) {
            ctx.addIssue({
              code: z.ZodIssueCode.custom,
              message: `${capitalize(entry.key)} is required`,
              path: ["authCredentials", index, "value"],
            });
          }
        });

        const fallbackTtl = (data.authFallbackTtl ?? "").trim();
        // digits-only implies non-negative; no separate sign/number check needed
        if (
          fallbackTtl.length > 0 &&
          (!/^\d+$/.test(fallbackTtl) || Number(fallbackTtl) > 31_536_000)
        ) {
          ctx.addIssue({
            code: z.ZodIssueCode.custom,
            message:
              "Fallback lifetime must be a whole number of seconds, at most 31,536,000 (one year)",
            path: ["authFallbackTtl"],
          });
        }
      }
      validateHeaders(data.headers, ctx);

      // The backend refuses to send stored secrets to a new URL, so an edit that changes it has to
      // carry them again.
      const urlChanged = Boolean(
        data.id &&
        storedProvider &&
        data.url.trim() !== storedProvider.base_url,
      );
      if (data.id && storedProvider) {
        validateMaskedHeaders(
          data.headers,
          ctx,
          storedProvider.headers,
          urlChanged,
        );
      }
      if (urlChanged && storedProvider) {
        if (data.authMode === "token") {
          data.authCredentials?.forEach((entry, index) => {
            if (entry.value === AUTH_SECRET_SENTINEL) {
              ctx.addIssue({
                code: z.ZodIssueCode.custom,
                message: "Enter this secret again to change the URL",
                path: ["authCredentials", index, "value"],
              });
            }
          });
        } else if (hasStoredApiKey(storedProvider) && !data.apiKey) {
          ctx.addIssue({
            code: z.ZodIssueCode.custom,
            message: "Enter the API key again to change the URL",
            path: ["apiKey"],
          });
        }
      }

      // Validate query params: same rules as headers (both key/value required, unique keys)
      if (data.queryParams) {
        const paramKeys: string[] = [];

        data.queryParams.forEach((param, index) => {
          const hasKey = param.key.trim().length > 0;
          const hasValue = param.value.trim().length > 0;

          if ((hasKey || hasValue) && !hasKey) {
            ctx.addIssue({
              code: z.ZodIssueCode.custom,
              message: "Query parameter key is required",
              path: ["queryParams", index, "key"],
            });
          }

          if ((hasKey || hasValue) && !hasValue) {
            ctx.addIssue({
              code: z.ZodIssueCode.custom,
              message: "Query parameter value is required",
              path: ["queryParams", index, "value"],
            });
          }

          if (hasKey) {
            const trimmedKey = param.key.trim();
            if (paramKeys.includes(trimmedKey)) {
              ctx.addIssue({
                code: z.ZodIssueCode.custom,
                message: "Query parameter key must be unique",
                path: ["queryParams", index, "key"],
              });
            } else {
              paramKeys.push(trimmedKey);
            }
          }
        });
      }
      if (!data.id && (!data.providerName || data.providerName.length === 0)) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          message: "Provider name is required",
          path: ["providerName"],
        });
      }

      if (
        !data.id &&
        data.providerName &&
        existingProviderNames?.includes(data.providerName)
      ) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          message: "Provider name already exists",
          path: ["providerName"],
        });
      }
    });

export const createAIProviderFormSchema = (
  existingProviderNames?: string[],
  storedProvider?: StoredProviderCredentials,
) =>
  z.union([
    // built-in providers have no URL field, so the stored URL always stays
    CloudAIProviderDetailsFormSchema.superRefine((data, ctx) => {
      if (storedProvider && supportsProviderHeaders(data.provider)) {
        validateMaskedHeaders(data.headers, ctx, storedProvider.headers, false);
      }
    }),
    VertexAIProviderDetailsFormSchema,
    createCustomProviderDetailsFormSchema(
      existingProviderNames,
      storedProvider,
    ),
  ]);

export const AIProviderFormSchema = createAIProviderFormSchema();

export type AIProviderFormType = z.infer<typeof AIProviderFormSchema>;
