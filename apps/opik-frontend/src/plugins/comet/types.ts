import { APIWorkspaceMember } from "@/plugins/comet/useWorkspaceMembers";

export interface User {
  apiKeys: string[];
  defaultWorkspace: string;
  email: string;
  emailVerificationRequired?: boolean;
  gitHub: boolean;
  loggedIn: boolean;
  orgReachedTraceLimit?: boolean;
  profileImages: ProfileImages;
  sagemakerRestrictions?: boolean;
  suspended: boolean;
  userName: string;
}

export interface GetTeams {
  teams: Team[];
}

export interface Team {
  admin: boolean;
  default_team: boolean;
  organizationId: string;
  payment_plan: string;
  teamId: string;
  teamName: string;
}

export interface ProfileImages {
  small: string;
  large: string;
}

export const ORGANIZATION_PLAN_ENTERPRISE = "enterprise_organization";

export enum ORGANIZATION_ROLE_TYPE {
  admin = "ADMIN",
  member = "MEMBER",
  opik = "LLM_ONLY",
  viewOnly = "VIEW_ONLY_MEMBER",
  emAndMPMOnly = "EM_AND_MPM_ONLY",
}

export enum WORKSPACE_ROLE_TYPE {
  owner = "Workspace owner",
  member = "Workspace member",
}

export interface Organization {
  id: string;
  name: string;
  paymentPlan: string;
  role: ORGANIZATION_ROLE_TYPE;
  onlyAdminsInviteByEmail: boolean;
  workspaceRolesEnabled: boolean;
  costIntelligenceEnabled: boolean;
}

export enum ManagementPermissionsNames {
  MANAGEMENT = "management",
  PROJECT_VISIBILITY = "project_visibility",
  PROJECT_CREATE = "project_create",
  PROJECT_DELETE = "project_delete",
  INVITE_USERS = "invite_users_to_workspace",
  EXPERIMENT_VIEW = "experiment_view",
  EXPERIMENT_CREATE = "experiment_create",
  DASHBOARD_VIEW = "dashboard_view",
  DASHBOARD_CREATE = "dashboard_create",
  DASHBOARD_EDIT = "dashboard_edit",
  DASHBOARD_DELETE = "dashboard_delete",
  DATASET_VIEW = "dataset_view",
  DATASET_CREATE = "dataset_create",
  DATASET_EDIT = "dataset_edit",
  DATASET_DELETE = "dataset_delete",
  PROJECT_DATA_VIEW = "project_data_view",
  ANNOTATION_QUEUE_CREATE = "annotation_queue_create",
  ANNOTATION_QUEUE_EDIT = "annotation_queue_edit",
  ANNOTATION_QUEUE_DELETE = "annotation_queue_delete",
  TRACE_DELETE = "trace_delete",
  TRACE_SPAN_THREAD_ANNOTATE = "trace_span_thread_annotate",
  TRACE_SPAN_THREAD_LOG = "trace_span_thread_log",
  PROMPT_VIEW = "prompt_view",
  PROMPT_CREATE = "prompt_create",
  PROMPT_EDIT = "prompt_edit",
  PROMPT_DELETE = "prompt_delete",
  OPTIMIZATION_RUN_VIEW = "optimization_run_view",
  OPTIMIZATION_RUN_DELETE = "optimization_run_delete",
  WORKSPACE_SETTINGS_CONFIGURE = "workspace_settings_configure",
  AI_PROVIDER_UPDATE = "ai_provider_update",
  ONLINE_EVALUATION_RULE_VIEW = "online_evaluation_rule_view",
  ONLINE_EVALUATION_RULE_UPDATE = "online_evaluation_rule_update",
  ALERT_VIEW = "alert_view",
  ALERT_UPDATE = "alert_update",
  GUARDRAIL_POLICY_VIEW = "guardrail_policy_view",
  GUARDRAIL_POLICY_UPDATE = "guardrail_policy_update",
  PROJECT_EDIT = "project_edit",
  FEEDBACK_DEFINITION_UPDATE = "feedback_definition_update",
  ENVIRONMENT_UPDATE = "environment_update",
  AGENT_CONFIG_UPDATE = "agent_config_update",
  DIAGNOSTICS_USE = "diagnostics_use",
  DIAGNOSTICS_CONFIGURE = "diagnostics_configure",
  DAILY_BRIEFING_USE = "daily_briefing_use",
  DAILY_BRIEFING_CONFIGURE = "daily_briefing_configure",
  PLAYGROUND_USE = "playground_use",
  AGENT_PLAYGROUND_USE = "agent_playground_use",
  OPTIMIZATION_STUDIO_USE = "optimization_studio_use",
}

export interface UserPermission {
  permissionName: ManagementPermissionsNames;
  permissionValue: "true" | "false";
}

export interface Workspace {
  workspaceId: string;
  workspaceName: string;
  organizationId: string;
  default: boolean;
  createdAt?: number;
  workspaceOwner?: string;
  workspaceCreator?: string;
  collaborationFeaturesDisabled?: boolean;
}

export interface OrganizationMember {
  userName: string;
  email: string;
  role: ORGANIZATION_ROLE_TYPE;
}

export interface WorkspaceMember extends APIWorkspaceMember {
  id: string;
  role: string;
  roleId?: string;
  isAdmin: boolean;
  permissions: UserPermission[];
  permissionMismatch?: {
    message: string;
  };
}

export enum WorkspaceRoleType {
  DEFAULT = "DEFAULT",
  CUSTOM = "CUSTOM",
}

export interface WorkspaceRole {
  roleId: string;
  roleName: string;
  description: string;
  roleType: WorkspaceRoleType;
  permissions: string[];
  organizationId?: string;
  inheritedRoleId?: string | null;
  createdBy?: string | null;
  createdAt?: string | null;
  lastUpdatedBy?: string | null;
  lastUpdatedAt?: string | null;
  usersCount?: number;
  workspacesCount?: number;
}
