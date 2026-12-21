export interface Permissions {
  canViewExperiments: boolean;
  canCreateExperiments: boolean;
  canViewDashboards: boolean;
  canCreateDashboards: boolean;
  canEditDashboards: boolean;
  canDeleteDashboards: boolean;
  canViewDatasets: boolean;
  canCreateDatasets: boolean;
  canEditDatasets: boolean;
  canViewProjectData: boolean;
  canDeleteDatasets: boolean;
  canDeleteProjects: boolean;
  canCreateAnnotationQueues: boolean;
  canEditAnnotationQueues: boolean;
  canDeleteAnnotationQueues: boolean;
  canDeleteTraces: boolean;
  canViewPrompts: boolean;
  canCreatePrompts: boolean;
  canEditPrompts: boolean;
  canDeletePrompts: boolean;
  canDeleteOptimizationRuns: boolean;
  canConfigureWorkspaceSettings: boolean;
  canUpdateAIProviders: boolean;
  canCreateProjects: boolean;
  canViewOnlineEvaluationRules: boolean;
  canUpdateOnlineEvaluationRules: boolean;
  canViewGuardrailPolicies: boolean;
  canUpdateGuardrailPolicies: boolean;
  canViewAlerts: boolean;
  canUpdateAlerts: boolean;
  canAnnotateTraceSpanThread: boolean;
  canLogTraceSpanThread: boolean;
  canUsePlayground: boolean;
  canViewAgentPlayground: boolean;
  canUseOptimizationStudio: boolean;
  canViewOptimizationRuns: boolean;
}

export interface PermissionsContextValue {
  permissions: Permissions;
  isPending: boolean;
}

export const DEFAULT_PERMISSIONS: PermissionsContextValue = {
  permissions: {
    canViewExperiments: true,
    canCreateExperiments: true,
    canViewDashboards: true,
    canCreateDashboards: true,
    canEditDashboards: true,
    canDeleteDashboards: true,
    canViewDatasets: true,
    canCreateDatasets: true,
    canEditDatasets: true,
    canViewProjectData: true,
    canDeleteDatasets: true,
    canDeleteProjects: true,
    canCreateAnnotationQueues: true,
    canEditAnnotationQueues: true,
    canDeleteAnnotationQueues: true,
    canDeleteTraces: true,
    canViewPrompts: true,
    canCreatePrompts: true,
    canEditPrompts: true,
    canDeletePrompts: true,
    canDeleteOptimizationRuns: true,
    canConfigureWorkspaceSettings: true,
    canUpdateAIProviders: true,
    canCreateProjects: true,
    canViewOnlineEvaluationRules: true,
    canUpdateOnlineEvaluationRules: true,
    canViewGuardrailPolicies: true,
    canUpdateGuardrailPolicies: true,
    canViewAlerts: true,
    canUpdateAlerts: true,
    canAnnotateTraceSpanThread: true,
    canLogTraceSpanThread: true,
    canUsePlayground: true,
    canViewAgentPlayground: true,
    canUseOptimizationStudio: true,
    canViewOptimizationRuns: true,
  },
  isPending: false,
};
