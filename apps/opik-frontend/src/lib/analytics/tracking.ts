import useAppStore from "@/store/AppStore";

const EVENT_PREFIX = "opik_";

export const OpikEvent = {
  ONBOARDING_AGENT_NAME_SUBMITTED: "opik_onboarding_agent_name_submitted",
  ONBOARDING_FIRST_TRACE_RECEIVED: "opik_onboarding_first_trace_received",
  ONBOARDING_SKIPPED: "opik_onboarding_skipped",
  ONBOARDING_PROMPT_ACTION: "opik_onboarding_prompt_action",
  ONBOARDING_API_KEY_COPIED: "opik_onboarding_api_key_copied",
  ONBOARDING_INTEGRATION_OPENED: "opik_onboarding_integration_opened",
  ONBOARDING_SETUP_COPIED: "opik_onboarding_setup_copied",
  ONBOARDING_UV_INSTALL_CLICKED: "opik_onboarding_uv_install_clicked",
  ONBOARDING_INSTALL_COPIED: "opik_onboarding_install_copied",
  ONBOARDING_CODE_COPIED: "opik_onboarding_code_copied",
  ONBOARDING_TAB_CHANGED: "opik_onboarding_tab_changed",
  ONBOARDING_BACK_CLICKED: "opik_onboarding_back_clicked",
  ONBOARDING_EXPLORE_CLICKED: "opik_onboarding_explore_clicked",
  ONBOARDING_DEMO_PROJECT_CLICKED: "opik_onboarding_demo_project_clicked",
  ONBOARDING_EXAMPLE_RUN: "opik_onboarding_example_run",
  MOBILE_ONBOARDING_ABANDONED: "opik_mobile_onboarding_abandoned",
  MOBILE_ONBOARDING_EMAIL_SENT: "opik_mobile_onboarding_email_sent",
  EVAL_SUITE_UI_CONFIGURED: "opik_eval_suite_ui_configured",
  AGENT_CONFIG_UI_DEPLOYED: "opik_agent_config_ui_deployed",
  OPTIMIZATION_WIZARD_STARTED: "opik_optimization_wizard_started",
  FILTER_APPLIED: "opik_filter_applied",
  FILTER_REMOVED: "opik_filter_removed",
  FILTER_PINNED: "opik_filter_pinned",
  FILTER_UNPINNED: "opik_filter_unpinned",
  FILTER_DIALOG_OPENED: "opik_filter_dialog_opened",
  FILTER_DIALOG_CLOSED_WITHOUT_SELECTION:
    "opik_filter_dialog_closed_without_selection",
  FILTERS_ACTIVE_COUNT: "opik_filters_active_count",
  PINNED_FILTERS_COUNT: "opik_pinned_filters_count",
  EXPLAIN_CLICKED: "opik_explain_clicked",
  EXPLAIN_COMPLETED: "opik_explain_completed",
  EXPLAIN_ERRORED: "opik_explain_errored",
  EXPLAIN_CONTINUE_CLICKED: "opik_explain_continue_clicked",
  EXPLAIN_RETRIED: "opik_explain_retried",
  QUICK_FILTER_APPLIED: "opik_quick_filter_applied",
  DIAGNOSTICS_RUN_CLICKED: "opik_diagnostics_run_clicked",
  DIAGNOSTICS_RUN_COMPLETED: "opik_diagnostics_run_completed",
  DIAGNOSTICS_RUN_FAILED: "opik_diagnostics_run_failed",
  DIAGNOSTICS_TRY_AGAIN_CLICKED: "opik_diagnostics_try_again_clicked",
  DIAGNOSTICS_AUTO_ENABLED: "opik_diagnostics_auto_enabled",
  DIAGNOSTICS_AUTO_DISABLED: "opik_diagnostics_auto_disabled",
  DIAGNOSTICS_ISSUE_RESOLVED: "opik_diagnostics_issue_resolved",
  DIAGNOSTICS_ISSUE_REOPENED: "opik_diagnostics_issue_reopened",
  DIAGNOSTICS_CONTINUE_WITH_OLLIE: "opik_diagnostics_continue_with_ollie",
  TOPICS_SORT_CHANGED: "opik_topics_sort_changed",
  TOPICS_VIEW_ALL_LOGS_CLICKED: "opik_topics_view_all_logs_clicked",
  TOPICS_PAGE_VIEWED: "opik_topics_page_viewed",
  TOPICS_NAV_BADGE_SHOWN: "opik_topics_nav_badge_shown",
  TOPICS_TOPIC_OPENED: "opik_topics_topic_opened",
  TOPICS_SAMPLE_TRACE_OPENED: "opik_topics_sample_trace_opened",
  TRACE_ERROR_EXPANDED: "opik_trace_error_expanded",
  // Named after the surface they come from, not the control they sit on: the
  // MCP entry points will multiply, and `opik_mcp_popover_opened` would not say
  // which one opened. `opik_mcp_banner_*` below is the same shape.
  MCP_HINT_SHOWN: "opik_mcp_hint_shown",
  MCP_HINT_OPENED: "opik_mcp_hint_opened",
  MCP_HINT_CLOSED: "opik_mcp_hint_closed",
  MCP_HINT_CLIENT_CLICKED: "opik_mcp_hint_client_clicked",
  MCP_HINT_PROMPT_COPIED: "opik_mcp_hint_prompt_copied",
  MCP_HINT_DOCS_CLICKED: "opik_mcp_hint_docs_clicked",
  MCP_BANNER_SHOWN: "opik_mcp_banner_shown",
  MCP_BANNER_CTA_CLICKED: "opik_mcp_banner_cta_clicked",
  MCP_BANNER_DISMISSED: "opik_mcp_banner_dismissed",
  // Ollie charts on dashboards. The adds and saves happen in Ollie, which reports them itself.
  DASHBOARD_ASK_OLLIE_CLICKED: "opik_dashboard_ask_ollie_clicked",
  DASHBOARD_EDIT_IN_OLLIE_CLICKED: "opik_dashboard_edit_in_ollie_clicked",
  DASHBOARD_OLLIE_WIDGET_REMOVED: "opik_dashboard_ollie_widget_removed",
  DASHBOARD_OLLIE_WIDGET_LOAD_FAILED: "opik_dashboard_ollie_widget_load_failed",
  DASHBOARD_VIEW_WIDGET_REMOVED: "opik_dashboard_view_widget_removed",
  DASHBOARD_VIEW_WIDGET_LOAD_FAILED: "opik_dashboard_view_widget_load_failed",
  DASHBOARD_VIEW_WIDGET_VERSION_CHANGED:
    "opik_dashboard_view_widget_version_changed",
  DASHBOARD_OPENED: "opik_dashboard_opened",
  DASHBOARD_CREATED: "opik_dashboard_created",
  DASHBOARD_WIDGET_ADDED: "opik_dashboard_widget_added",
  DASHBOARD_PINNED: "opik_dashboard_pinned",
  DASHBOARD_UNPINNED: "opik_dashboard_unpinned",
  ANNOTATION_QUEUE_VIEW_OLLIE_CLICKED:
    "opik_annotation_queue_view_ollie_clicked",
  ANNOTATION_QUEUE_VIEW_FAILED: "opik_annotation_queue_view_failed",
  COST_CENTER_LINK_CLICKED: "opik_cost_center_link_clicked",
  COST_BREAKDOWN_OPENED: "opik_cost_breakdown_opened",
  COST_BREAKDOWN_DOCS_CLICKED: "opik_cost_breakdown_docs_clicked",
} as const;

type OpikEventValues = (typeof OpikEvent)[keyof typeof OpikEvent];
export type OpikEventName = OpikEventValues extends never
  ? string
  : OpikEventValues;

type EventProperties = Record<string, unknown>;

// A page can open before Segment starts, so its first events wait here. Installs without Segment never
// send them, which is why the list has a limit.
const MAX_WAITING_EVENTS = 50;
const waitingEvents: Array<[OpikEventName, EventProperties]> = [];

const sendEvent = (event: OpikEventName, properties: EventProperties) => {
  const prefixedEvent = event.startsWith(EVENT_PREFIX)
    ? event
    : EVENT_PREFIX + event;
  const environment =
    window.environmentVariablesOverwrite?.OPIK_ANALYTICS_ENVIRONMENT;

  window.analytics.track(prefixedEvent, { ...properties, environment });
};

export const trackEvent = (
  event: OpikEventName,
  properties?: EventProperties,
) => {
  try {
    const workspace = useAppStore.getState().activeWorkspaceName || undefined;
    const enrichedProperties = { ...properties, workspace };

    if (window.analytics) {
      sendEvent(event, enrichedProperties);
    } else if (waitingEvents.length < MAX_WAITING_EVENTS) {
      waitingEvents.push([event, enrichedProperties]);
    }
  } catch {
    // no-op when Segment isn't available
  }
};

export const sendWaitingEvents = () => {
  waitingEvents.splice(0).forEach((waiting) => sendEvent(...waiting));
};
