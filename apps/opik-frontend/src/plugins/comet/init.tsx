/// <reference types="@types/segment-analytics" />

import * as Sentry from "@sentry/react";
import { APP_VERSION } from "@/constants/app";
import { router } from "@/v2/router";
import { initGTM } from "@/plugins/comet/analytics/gtm";
import { initReo } from "@/plugins/comet/analytics/reo";
import { initPosthog } from "@/plugins/comet/posthog";
import { isOnPremise, isProduction, loadScript } from "@/plugins/comet/utils";
import { initAnalytics } from "./analytics";
import useAnalyticsStore from "./analytics/analyticsStore";

type EnvironmentVariablesOverwrite = {
  OPIK_SEGMENT_ID?: string;
  OPIK_ANALYTICS_ID?: string;
  OPIK_REO_CLIENT_ID?: string;
  OPIK_FE_SENTRY_DSN?: string;
  OPIK_POSTHOG_KEY: string;
  OPIK_POSTHOG_HOST: string;
  OPIK_ANALYTICS_ENVIRONMENT?: string;
  PRODUCTION: boolean;
  ON_PREMISE: boolean;
};

declare global {
  interface Window {
    analytics: SegmentAnalytics.AnalyticsJS;
    dataLayer: Array<Record<string, unknown>>;
    environmentVariablesOverwrite?: EnvironmentVariablesOverwrite;
  }
}

loadScript(location.origin + `/config.js?version=${new Date().getTime()}`).then(
  () => {
    initPosthog(
      window.environmentVariablesOverwrite?.OPIK_POSTHOG_KEY,
      window.environmentVariablesOverwrite?.OPIK_POSTHOG_HOST,
    );
    initAnalytics(window.environmentVariablesOverwrite?.OPIK_SEGMENT_ID);
    initGTM(window.environmentVariablesOverwrite?.OPIK_ANALYTICS_ID);
    initReo(window.environmentVariablesOverwrite?.OPIK_REO_CLIENT_ID);
    useAnalyticsStore.setState({ isReady: true });

    // Last, so that a failure here does not stop the tools above
    const sentryDsn = window.environmentVariablesOverwrite?.OPIK_FE_SENTRY_DSN;
    if (sentryDsn && isProduction() && !isOnPremise()) {
      Sentry.init({
        dsn: sentryDsn,
        integrations: [
          Sentry.tanstackRouterBrowserTracingIntegration(router),
          // The router reports its page changes itself
          Sentry.breadcrumbsIntegration({ history: false }),
        ],
        tracesSampleRate: 1.0,
        release: APP_VERSION,
      });
    }
  },
);
