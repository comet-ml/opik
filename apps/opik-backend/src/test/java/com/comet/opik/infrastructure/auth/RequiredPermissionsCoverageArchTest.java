package com.comet.opik.infrastructure.auth;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;

import java.lang.annotation.Annotation;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;

/**
 * Architectural guard for {@link RequiredPermissions} on mutating endpoints.
 * <p>
 * <b>An absent annotation is not a default-deny — it demands nothing.</b>
 * {@link RequiredPermissionsResolver#getRequiredPermissions} returns an empty list when the annotation is
 * missing, and {@code RemoteAuthService} drops the empty field from the auth request. The auth service is then
 * asked "is this caller in the workspace?" rather than "may this caller do this?", so every member — read-only
 * roles included — and every organization auditor, who reaches all workspaces of its organization, may call it.
 * <p>
 * A permission read-only roles hold is no better on a write. Read-only roles and auditors hold every
 * {@code *_VIEW} permission and {@code ANNOTATION_QUEUE_RESULTS_EXPORT}, so a write gated only by those is open to
 * them all the same.
 * <p>
 * The Read role also holds {@code ANNOTATION_QUEUE_ANNOTATE} and {@code AGENT_PLAYGROUND_USE}, and this check
 * leaves them out on purpose: they are Read's writes (annotating queue items, driving a local runner), and auditors
 * don't hold them. So a write gated by them passes this check and stays open to the Read role, by design.
 * <p>
 * Two rules follow, over every mutating endpoint the auth filter authenticates ({@code v1/private} and the
 * authenticated {@code v1/internal} resources):
 * <ul>
 * <li>It declares a non-empty {@link RequiredPermissions}, unless it is in {@link #DELIBERATELY_UNGATED}.</li>
 * <li>If every permission it declares is one read-only roles hold, it is in {@link #OPEN_TO_READ_ONLY_ROLES}: a
 * {@code POST} that only reads, carrying a body too large for a query string, or a write that is deliberately open
 * to read-only callers.</li>
 * </ul>
 * Both lists are meant to be awkward to extend: an entry is a decision that read-only roles and auditors may
 * call that endpoint, and it needs a comment saying why.
 */
@AnalyzeClasses(packages = "com.comet.opik.api.resources.v1", importOptions = ImportOption.DoNotIncludeTests.class)
class RequiredPermissionsCoverageArchTest {

    private static final String PRIVATE_PACKAGE = "com.comet.opik.api.resources.v1.priv";

    private static final Set<Class<? extends Annotation>> MUTATING_VERBS = Set.of(POST.class, PUT.class,
            DELETE.class, PATCH.class);

    /**
     * Endpoints reviewed and found not to need a workspace permission, as {@code SimpleClassName.methodName}.
     */
    private static final Set<String> DELIBERATELY_UNGATED = Set.of(
            // Answers "does this caller have access to this workspace?" and writes nothing. The auth filter has
            // already decided that by the time the handler runs, so the body only echoes the outcome. Demanding
            // a permission to ask the question would be circular — and would change a 204 into a 403 that means
            // the opposite of what the caller asked.
            "AuthenticationResource.checkAccess",
            // A read that is a POST only to carry a span's usage map. It prices that usage in memory and writes
            // nothing, and it shows no more than the ungated GET of the same prices, which any member may read.
            "ModelPricesResource.resolve",
            // The same read for up to 100 spans at once, priced with one load of the prices.
            "ModelPricesResource.resolveBatch");

    /**
     * Mutating endpoints gated only by permissions read-only roles hold, and so open to them and to auditors, as
     * {@code SimpleClassName.methodName}. Most only read; a few write, but nothing another user sees.
     */
    private static final Set<String> OPEN_TO_READ_ONLY_ROLES = Set.of(
            // Reads sent as POST because their filters, ids or queries don't fit in a query string.
            "AnalyticsQueriesPublicResource.runQuery",
            "AnalyticsQueriesResource.executeQuery",
            "AnalyticsQueriesResource.executeScopedQuery",
            "AnnotationQueuesResource.searchAnnotationQueueItems",
            "DashboardsResource.runWidgetQuery",
            "DatasetVersionsResource.retrieveVersion",
            "DatasetsResource.getDatasetByIdentifier",
            "DatasetsResource.streamDatasetExperimentItems",
            "DatasetsResource.streamDatasetItems",
            "ExperimentsResource.streamExperimentItems",
            "ExperimentsResource.streamExperiments",
            "InsightsViewsResource.runWidgetQuery",
            "ProjectsResource.getProjectKpiCards",
            "ProjectsResource.getProjectMetrics",
            "ProjectsResource.retrieveProject",
            "PromptResource.getPromptsByCommits",
            "PromptResource.retrievePromptVersion",
            "PromptResource.retrievePromptVersionsByIds",
            "SpansResource.searchSpans",
            "TracesResource.getTraceThread",
            "TracesResource.searchTraceThreads",
            "TracesResource.searchTraces",
            "WorkspacesResource.costsSummary",
            "WorkspacesResource.getCost",
            "WorkspacesResource.getMetric",
            "WorkspacesResource.getWorkspaceSpanMetric",
            "WorkspacesResource.getWorkspaceTokenUsageNames",
            "WorkspacesResource.metricsSummary",
            // Exporting a dataset is reading it: the export job only produces a CSV of what DATASET_VIEW shows,
            // and marking a job viewed only hides its failure notice.
            "DatasetsResource.markDatasetExportJobViewed",
            "DatasetsResource.startDatasetExport",
            // The assistant's own chat state, stored per user rather than per workspace, so writing it changes
            // nothing anyone else sees. Every role that may chat with the assistant keeps its history.
            "OllieStateResource.delete",
            "OllieStateResource.upload");

    @ArchTest
    static final ArchRule mutating_endpoints_must_declare_required_permissions = methods()
            .that(new AuthenticatedMutatingEndpoint())
            .should(declareRequiredPermissionsOrBeUngated())
            .because("""
                    a missing @RequiredPermissions is not a default-deny: the resolver returns an empty list, \
                    RemoteAuthService omits the field, and the write is gated on workspace membership alone, \
                    which read-only roles and organization auditors pass. Annotate the endpoint. Use \
                    DELIBERATELY_UNGATED, with a reason, only when a workspace permission is genuinely the \
                    wrong question for this call
                    """);

    @ArchTest
    static final ArchRule mutating_endpoints_gated_only_by_read_only_role_permissions_must_be_listed = methods()
            .that(new AuthenticatedMutatingEndpoint())
            .should(beOpenToReadOnlyRolesWhenGatedOnlyByTheirPermissions())
            .because("""
                    read-only roles and organization auditors hold every *_VIEW permission and \
                    ANNOTATION_QUEUE_RESULTS_EXPORT, so a write gated only by those is open to them. Require the \
                    permission that matches the write. Add \
                    the endpoint to OPEN_TO_READ_ONLY_ROLES, with a reason, only when it reads or is meant to be \
                    open to read-only callers
                    """);

    /**
     * An entry that no longer matches has been fixed, renamed or deleted, and would silently exempt a future
     * endpoint that reuses the name.
     */
    @ArchTest
    static final ArchRule listed_endpoints_must_not_be_stale = methods()
            .that(new AuthenticatedMutatingEndpoint())
            .should(new ArchCondition<>(
                    "leave no stale DELIBERATELY_UNGATED or OPEN_TO_READ_ONLY_ROLES entry behind") {

                private final Set<String> unannotated = new HashSet<>();
                private final Set<String> gatedOnlyByReadOnlyRolePermissions = new HashSet<>();

                @Override
                public void check(JavaMethod method, ConditionEvents events) {
                    if (!method.isAnnotatedWith(RequiredPermissions.class)) {
                        unannotated.add(identifier(method));
                    } else if (isGatedOnlyByReadOnlyRolePermissions(method)) {
                        gatedOnlyByReadOnlyRolePermissions.add(identifier(method));
                    }
                }

                @Override
                public void finish(ConditionEvents events) {
                    reportStale(events, "DELIBERATELY_UNGATED", DELIBERATELY_UNGATED, unannotated);
                    reportStale(events, "OPEN_TO_READ_ONLY_ROLES", OPEN_TO_READ_ONLY_ROLES,
                            gatedOnlyByReadOnlyRolePermissions);
                }

                private void reportStale(ConditionEvents events, String listName, Set<String> list,
                        Set<String> matching) {
                    List<String> stale = list.stream()
                            .filter(entry -> !matching.contains(entry))
                            .sorted()
                            .toList();
                    if (!stale.isEmpty()) {
                        events.add(SimpleConditionEvent.violated(stale,
                                "%s entries no longer match an endpoint they describe, remove them: %s"
                                        .formatted(listName, String.join(", ", stale))));
                    }
                }
            })
            .because("an entry that no longer matches would silently exempt a future endpoint reusing that name");

    private static ArchCondition<JavaMethod> declareRequiredPermissionsOrBeUngated() {
        return new ArchCondition<>("declare a non-empty @RequiredPermissions, or be deliberately ungated") {
            @Override
            public void check(JavaMethod method, ConditionEvents events) {
                String identifier = identifier(method);
                if (DELIBERATELY_UNGATED.contains(identifier)) {
                    return;
                }
                if (!method.isAnnotatedWith(RequiredPermissions.class)) {
                    events.add(SimpleConditionEvent.violated(method,
                            "%s is a mutating endpoint with no @RequiredPermissions".formatted(identifier)));
                    return;
                }
                // An empty value array reaches the auth service exactly like a missing annotation.
                if (requiredPermissions(method).isEmpty()) {
                    events.add(SimpleConditionEvent.violated(method,
                            "%s declares @RequiredPermissions with no permissions, which is gated on workspace membership alone — same as omitting it"
                                    .formatted(identifier)));
                }
            }
        };
    }

    private static ArchCondition<JavaMethod> beOpenToReadOnlyRolesWhenGatedOnlyByTheirPermissions() {
        return new ArchCondition<>(
                "require a permission read-only roles don't hold, or be listed as open to read-only roles") {
            @Override
            public void check(JavaMethod method, ConditionEvents events) {
                String identifier = identifier(method);
                if (isGatedOnlyByReadOnlyRolePermissions(method) && !OPEN_TO_READ_ONLY_ROLES.contains(identifier)) {
                    events.add(SimpleConditionEvent.violated(method,
                            "%s is a mutating endpoint gated only by permissions read-only roles hold %s"
                                    .formatted(identifier, requiredPermissions(method))));
                }
            }
        };
    }

    private static boolean isGatedOnlyByReadOnlyRolePermissions(JavaMethod method) {
        List<WorkspaceUserPermission> permissions = requiredPermissions(method);
        return !permissions.isEmpty() && permissions.stream().allMatch(
                RequiredPermissionsCoverageArchTest::isHeldByReadOnlyRoles);
    }

    /**
     * The permissions read-only roles hold for reading. Exporting annotation results is reading them. The Read
     * role's two writes are left out, see the class Javadoc.
     */
    private static boolean isHeldByReadOnlyRoles(WorkspaceUserPermission permission) {
        return permission.name().endsWith("_VIEW")
                || permission == WorkspaceUserPermission.ANNOTATION_QUEUE_RESULTS_EXPORT;
    }

    private static List<WorkspaceUserPermission> requiredPermissions(JavaMethod method) {
        if (!method.isAnnotatedWith(RequiredPermissions.class)) {
            return List.of();
        }
        return Arrays.asList(method.getAnnotationOfType(RequiredPermissions.class).value());
    }

    private static String identifier(JavaMethod method) {
        return "%s.%s".formatted(method.getOwner().getSimpleName(), method.getName());
    }

    /**
     * Mutating endpoints of the resources the auth filter authenticates: everything in {@code v1/private}, and
     * the {@code v1/internal} resources whose path the filter authenticates too.
     */
    private static class AuthenticatedMutatingEndpoint extends DescribedPredicate<JavaMethod> {

        AuthenticatedMutatingEndpoint() {
            super("mutating JAX-RS endpoints the auth filter authenticates");
        }

        @Override
        public boolean test(JavaMethod method) {
            return MUTATING_VERBS.stream().anyMatch(method::isAnnotatedWith) && isAuthenticated(method);
        }

        /**
         * Resolves the endpoint's path from the class and method {@code @Path} together, as the auth filter does,
         * so a path split between the two is still checked.
         */
        private static boolean isAuthenticated(JavaMethod method) {
            JavaClass resource = method.getOwner();
            if (resource.getPackageName().startsWith(PRIVATE_PACKAGE)) {
                return true;
            }
            if (!resource.isAnnotatedWith(Path.class)) {
                return false;
            }
            String path = resource.getAnnotationOfType(Path.class).value();
            if (method.isAnnotatedWith(Path.class)) {
                path += "/" + method.getAnnotationOfType(Path.class).value();
            }
            return AuthFilter.requiresAuthentication(path.replaceAll("/{2,}", "/"));
        }
    }
}
