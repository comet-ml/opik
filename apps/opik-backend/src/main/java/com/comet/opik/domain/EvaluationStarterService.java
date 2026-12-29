package com.comet.opik.domain;

import com.comet.opik.api.AgentInsightsIssueStatus;
import com.comet.opik.api.Dataset;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetItemChanges;
import com.comet.opik.api.DatasetItemSource;
import com.comet.opik.api.DatasetType;
import com.comet.opik.api.DatasetVersion;
import com.comet.opik.api.EvaluationStarter;
import com.comet.opik.api.EvaluationStarterBuild;
import com.comet.opik.api.EvaluationStarterBuildReport;
import com.comet.opik.api.EvaluationStarterBuildRequest;
import com.comet.opik.api.EvaluationStarterBuildStatus;
import com.comet.opik.api.EvaluationStarterCase;
import com.comet.opik.api.EvaluationStarterCheck;
import com.comet.opik.api.EvaluationStarterCheckKind;
import com.comet.opik.api.EvaluationStarterFlow;
import com.comet.opik.api.EvaluationStarterGuide;
import com.comet.opik.api.EvaluationStarterOffer;
import com.comet.opik.api.EvaluationStarterOption;
import com.comet.opik.api.EvaluationStarterProposal;
import com.comet.opik.api.EvaluatorItem;
import com.comet.opik.api.InstantToUUIDMapper;
import com.comet.opik.api.Source;
import com.comet.opik.api.Trace;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.filter.TraceField;
import com.comet.opik.api.filter.TraceFilter;
import com.comet.opik.api.resources.v1.events.TestSuiteAssertionEvaluators;
import com.comet.opik.api.sorting.Direction;
import com.comet.opik.api.sorting.SortableFields;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.infrastructure.EvaluationStartersConfig;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.bi.AnalyticsService;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.Offload;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import lombok.Builder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.lang3.StringUtils;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

/**
 * Evaluation starters: what a project can be offered, and creating the dataset or test suite a user accepted.
 * <p>
 * A create is three steps the resource runs in order, because the dataset services read the request scope and the
 * item write is reactive: {@link #createDataset}, {@link #addCasesAndChecks}, {@link #recordBuild}. When a later step
 * fails the resource calls {@link #discard}, so no empty dataset is left behind.
 * <p>
 * Cases come written out, from the user's code, or as traces. A client that reads traces itself, such as a coding
 * agent, picks them with {@link #getGuide}. For one that does not, a build that Ollie runs on request picks them:
 * {@link #startBuild} asks for one, the build answers through {@link #reportBuild}.
 */
@Singleton
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class EvaluationStarterService {

    private static final String CREATED_EVENT = "opik_evaluation_starter_created";
    private static final String DISMISSED_EVENT = "opik_evaluation_starter_dismissed";
    private static final String TIMED_OUT = "timed_out";
    private static final String INPUT = "input";
    private static final String EXPECTED_OUTPUT = "expected_output";
    private static final String RECORDED_OUTPUT = "recorded_output";
    private static final String OUTPUT = "output";
    private static final String EARLIER_TURNS = "earlier_turns";
    private static final int MAX_EARLIER_TURNS = 20;
    private static final int EARLIER_TURNS_CONCURRENCY = 5;
    private static final Duration CLOCK_SLACK = Duration.ofDays(1);

    private final @NonNull TransactionTemplate transactionTemplate;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull ProjectService projectService;
    private final @NonNull DatasetService datasetService;
    private final @NonNull DatasetItemService datasetItemService;
    private final @NonNull TraceService traceService;
    private final @NonNull AgentInsightsIssueService issueService;
    private final @NonNull EvaluationStarterSignalDAO signalDAO;
    private final @NonNull EvaluationStarterCandidateDAO candidateDAO;
    private final @NonNull InstantToUUIDMapper instantToUUIDMapper;
    private final @NonNull EvaluationStarterBuildTrigger trigger;
    private final @NonNull AnalyticsService analyticsService;
    private final @NonNull Clock clock;
    private final @NonNull @Config("evaluationStarters") EvaluationStartersConfig config;
    private final @NonNull @Config("serviceToggles") ServiceTogglesConfig serviceToggles;

    public Mono<EvaluationStarterOffer> getOffer(@NonNull UUID projectId) {
        String workspaceId = requestContext.get().getWorkspaceId();
        projectService.validateProjectIdExists(projectId, workspaceId);
        // The issue service works in the request scope, so it is read before the chain starts.
        long openIssues = issueService.findIssues(projectId, null, null, AgentInsightsIssueStatus.OPEN, null,
                List.of(), 1, 1).total();

        Mono<StoredOffer> stored = Offload.blocking(() -> transactionTemplate.inTransaction(READ_ONLY,
                handle -> StoredOffer.builder()
                        .builds(handle.attach(EvaluationStarterBuildDAO.class)
                                .findAcceptedByProject(workspaceId, projectId))
                        .dismissed(handle.attach(EvaluationStarterDismissalDAO.class)
                                .exists(workspaceId, projectId))
                        .build()))
                .map(offer -> withoutDeletedSets(offer, workspaceId));

        return Mono.zip(stored, signalDAO.getSignals(projectId, windowStart(), windowEnd()))
                .map(tuple -> toOffer(projectId, tuple.getT1(),
                        tuple.getT2().toBuilder().openIssues(openIssues).build()));
    }

    /** What to look for and where to look first, for a client that picks the traces of a starter itself. */
    public Mono<EvaluationStarterGuide> getGuide(@NonNull UUID projectId, @NonNull EvaluationStarter starter) {
        projectService.validateProjectIdExists(projectId, requestContext.get().getWorkspaceId());
        return candidateDAO.find(starter, projectId, windowStart(), windowEnd())
                .map(candidates -> EvaluationStarterGuide.builder()
                        .id(starter)
                        .name(starter.getTitle())
                        .type(starter.getType())
                        .pick(starter.getPick())
                        .check(starter.getCheck())
                        .maxCases(config.maxCases())
                        .candidates(candidates)
                        .build());
    }

    private UUID windowStart() {
        return instantToUUIDMapper.toLowerBound(clock.instant().minus(config.signalWindow().toJavaDuration()));
    }

    // Ids carry the client's clock. One set far ahead would stay inside every window, so the window has an end, with
    // room for a clock that runs a little fast.
    private UUID windowEnd() {
        return instantToUUIDMapper.toUpperBound(clock.instant().plus(CLOCK_SLACK));
    }

    public void dismiss(@NonNull UUID projectId) {
        var ctx = requestContext.get();
        String workspaceId = ctx.getWorkspaceId();
        projectService.validateProjectIdExists(projectId, workspaceId);
        transactionTemplate.inTransaction(WRITE, handle -> {
            handle.attach(EvaluationStarterDismissalDAO.class).create(workspaceId, projectId, ctx.getUserName());
            return null;
        });
        log.info("Dismissed evaluation starters, project '{}', workspace '{}'", projectId, workspaceId);
        analyticsService.trackEvent(DISMISSED_EVENT, Map.of("project_id", projectId.toString()));
    }

    /** A build keeps the user's goal and a proposal drawn from the project's traces: it goes with the project. */
    public void deleteByProjectIds(@NonNull String workspaceId, @NonNull Set<UUID> projectIds) {
        if (projectIds.isEmpty()) {
            return;
        }
        transactionTemplate.inTransaction(WRITE, handle -> {
            handle.attach(EvaluationStarterBuildDAO.class).deleteByProjectIds(workspaceId, projectIds);
            handle.attach(EvaluationStarterDismissalDAO.class).deleteByProjectIds(workspaceId, projectIds);
            return null;
        });
    }

    public void undoDismissal(@NonNull UUID projectId) {
        String workspaceId = requestContext.get().getWorkspaceId();
        projectService.validateProjectIdExists(projectId, workspaceId);
        transactionTemplate.inTransaction(WRITE, handle -> {
            handle.attach(EvaluationStarterDismissalDAO.class).delete(workspaceId, projectId);
            return null;
        });
        log.info("Offering evaluation starters again, project '{}', workspace '{}'", projectId, workspaceId);
    }

    public EvaluationStarterBuild startBuild(@NonNull EvaluationStarterBuildRequest request) {
        if ((request.starterId() == null) == StringUtils.isBlank(request.goal())) {
            throw new BadRequestException("Pass exactly one of 'starter_id' and 'goal'");
        }
        if (!serviceToggles.isEvaluationStarterBuildsActive()) {
            throw new ClientErrorException(
                    "Builds are off on this deployment: pick the traces with the starter's guide, or write the cases from the code",
                    Response.Status.CONFLICT);
        }
        var ctx = requestContext.get();
        String workspaceId = ctx.getWorkspaceId();
        projectService.validateProjectIdExists(request.projectId(), workspaceId);

        UUID id = idGenerator.generateId();
        EvaluationStarterFlow flow = request.starterId() != null
                ? EvaluationStarterFlow.STARTER
                : EvaluationStarterFlow.GOAL;
        String starterId = request.starterId() == null ? null : request.starterId().getId();
        transactionTemplate.inTransaction(WRITE, handle -> {
            handle.attach(EvaluationStarterBuildDAO.class).create(id, workspaceId, request.projectId(),
                    flow.getValue(), starterId, request.harness(), EvaluationStarterBuildStatus.BUILDING.getValue(),
                    StringUtils.trimToNull(request.goal()), null, null, ctx.getUserName());
            return null;
        });
        log.info(
                "Starting an evaluation starter build, build '{}', flow '{}', starter '{}', project '{}', workspace '{}'",
                id, flow.getValue(), starterId, request.projectId(), workspaceId);

        // Outside the transaction: the call can take seconds and must not hold a connection.
        trigger.trigger(EvaluationStarterBuildTrigger.Request.builder()
                .buildId(id)
                .projectId(request.projectId())
                .workspaceId(workspaceId)
                .starterId(request.starterId())
                .goal(StringUtils.trimToNull(request.goal()))
                .maxCases(config.maxCases())
                .build())
                .ifPresent(reason -> transactionTemplate.inTransaction(WRITE, handle -> handle
                        .attach(EvaluationStarterBuildDAO.class)
                        .report(workspaceId, id, EvaluationStarterBuildStatus.FAILED.getValue(), null, null,
                                reason)));
        return getBuild(id);
    }

    public EvaluationStarterBuild getBuild(@NonNull UUID id) {
        EvaluationStarterBuild build = findBuild(requestContext.get().getWorkspaceId(), id);
        boolean overdue = build.status() == EvaluationStarterBuildStatus.BUILDING
                && build.createdAt().isBefore(clock.instant().minus(config.buildTimeout().toJavaDuration()));
        // A build that never reported reads as failed; the row keeps its status, so a late report still lands.
        return overdue
                ? build.toBuilder().status(EvaluationStarterBuildStatus.FAILED).failureReason(TIMED_OUT).build()
                : build;
    }

    /** Checked on the request thread, where the request scope is; the trace read and the write follow in the chain. */
    public Mono<EvaluationStarterBuild> reportBuild(@NonNull UUID id, @NonNull EvaluationStarterBuildReport report) {
        String workspaceId = requestContext.get().getWorkspaceId();
        EvaluationStarterBuild build = findBuild(workspaceId, id);
        if (build.starterId() != null && report.starterId() != null && build.starterId() != report.starterId()) {
            throw new BadRequestException(
                    "The report names another starter than its build, build starter '%s', reported starter '%s'"
                            .formatted(build.starterId().getId(), report.starterId().getId()));
        }
        if (build.status() != EvaluationStarterBuildStatus.BUILDING) {
            throw new ClientErrorException("The build already has a result, build '%s'".formatted(id),
                    Response.Status.CONFLICT);
        }
        EvaluationStarter starter = build.starterId() != null ? build.starterId() : report.starterId();
        String proposal = null;
        Mono<Void> tracesAreTheProjects = Mono.empty();
        switch (report.status()) {
            case READY -> {
                if (starter == null) {
                    throw new BadRequestException("A ready build started from a goal needs 'starter_id'");
                }
                if (CollectionUtils.isEmpty(report.cases())
                        || report.cases().stream().anyMatch(starterCase -> starterCase.traceId() == null)) {
                    throw new BadRequestException("A ready build needs cases, each with a 'trace_id'");
                }
                if (report.cases().size() > config.maxCases()) {
                    throw new BadRequestException("A ready build has more cases than a build may propose, limit '%d'"
                            .formatted(config.maxCases()));
                }
                requireEachTraceOnce(report.cases());
                List<EvaluationStarterCheck> checks = ListUtils.emptyIfNull(report.checks());
                validateChecks(starter, checks, report.cases());
                // The proposal is a model's output: a trace it names has to be one of this project's before it
                // is stored and shown to a client.
                tracesAreTheProjects = tracesOf(build.projectId(), report.cases().stream()
                        .map(EvaluationStarterCase::traceId)
                        .collect(Collectors.toSet()))
                        .then();
                proposal = JsonUtils.writeValueAsString(Map.of("cases", report.cases(), "checks", checks));
            }
            case TOO_FEW, TOO_BROAD, FAILED -> {
            }
            default -> throw new BadRequestException(
                    "A build reports 'ready', 'too_few', 'too_broad' or 'failed'");
        }
        String reportedProposal = proposal;
        String starterId = build.starterId() != null || report.starterId() == null
                ? null
                : report.starterId().getId();
        return tracesAreTheProjects.then(Offload.blocking(
                () -> storeReport(workspaceId, id, report, starterId, reportedProposal)));
    }

    private EvaluationStarterBuild storeReport(String workspaceId, UUID id, EvaluationStarterBuildReport report,
            String starterId, String reportedProposal) {
        int updated = transactionTemplate.inTransaction(WRITE, handle -> handle
                .attach(EvaluationStarterBuildDAO.class)
                .report(workspaceId, id, report.status().getValue(), starterId, reportedProposal,
                        report.failureReason()));
        if (updated == 0) {
            throw new ClientErrorException("The build already has a result, build '%s'".formatted(id),
                    Response.Status.CONFLICT);
        }
        log.info("Evaluation starter build reported, build '{}', status '{}', workspace '{}'", id,
                report.status().getValue(),
                workspaceId);
        return findBuild(workspaceId, id);
    }

    /** The proposal with its flow filled in: the build's own with one, else by whether the cases name traces. */
    public EvaluationStarterProposal withFlow(@NonNull EvaluationStarterProposal proposal) {
        if (proposal.buildId() == null) {
            if (proposal.flow() != null) {
                return proposal;
            }
            boolean namesTraces = proposal.cases().stream().anyMatch(starterCase -> starterCase.traceId() != null);
            return proposal.toBuilder()
                    .flow(namesTraces ? EvaluationStarterFlow.TRACES : EvaluationStarterFlow.CODE)
                    .build();
        }
        if (proposal.flow() != null && !isFromABuild(proposal.flow())) {
            // Left for the case check, which refuses the build.
            return proposal;
        }
        if (proposal.flow() != null
                && proposal.cases().stream().anyMatch(starterCase -> starterCase.traceId() == null)) {
            // Left for the case check, which says what is wrong with the cases before the build is looked up.
            return proposal;
        }
        EvaluationStarterBuild build = findBuild(requestContext.get().getWorkspaceId(), proposal.buildId());
        if (proposal.flow() != null && proposal.flow() != build.flow()) {
            throw new BadRequestException("The flow is not the build's, flow '%s', build flow '%s'"
                    .formatted(proposal.flow().getValue(), build.flow().getValue()));
        }
        return proposal.toBuilder().flow(build.flow()).build();
    }

    private static boolean isFromABuild(EvaluationStarterFlow flow) {
        return flow == EvaluationStarterFlow.STARTER || flow == EvaluationStarterFlow.GOAL;
    }

    public Dataset createDataset(@NonNull EvaluationStarterProposal proposal) {
        validateChecks(proposal.starterId(), proposal.checks(), proposal.cases());
        validateCases(proposal);
        return datasetService.save(Dataset.builder()
                .name(proposal.name())
                .projectId(proposal.projectId())
                .type(proposal.starterId().getType())
                .description(proposal.description())
                .build());
    }

    public Mono<Void> addCasesAndChecks(@NonNull Dataset dataset, @NonNull EvaluationStarterProposal proposal) {
        List<String> assertions = proposal.checks().stream()
                .filter(check -> check.kind() == EvaluationStarterCheckKind.ASSERTION)
                .map(EvaluationStarterCheck::text)
                .toList();
        List<EvaluatorItem> evaluators = dataset.type() == DatasetType.TEST_SUITE && !assertions.isEmpty()
                ? List.of(TestSuiteAssertionEvaluators.fromAssertions(assertions))
                : null;

        // The item service takes no items in a dataset's first version: the first carries the checks, the second
        // the cases.
        Mono<DatasetVersion> first = datasetItemService.applyDeltaChanges(dataset.id(), DatasetItemChanges.builder()
                .evaluators(evaluators)
                .build(), true);
        if (proposal.flow() == EvaluationStarterFlow.CODE) {
            List<DatasetItem> items = proposal.cases().stream().map(this::toItem).toList();
            return first.flatMap(version -> datasetItemService.applyDeltaChanges(dataset.id(),
                    DatasetItemChanges.builder().baseVersion(version.id()).addedItems(items).build(), false))
                    .then();
        }
        Map<UUID, EvaluationStarterCase> caseByTrace = proposal.cases().stream().collect(Collectors.toMap(
                EvaluationStarterCase::traceId, Function.identity(), (kept, repeated) -> kept, LinkedHashMap::new));
        Set<UUID> traceIds = caseByTrace.keySet();
        return first.flatMap(version -> tracesOf(proposal.projectId(), traceIds)
                .flatMapIterable(traces -> traces)
                // One read per case that is a later turn; a few at a time, in the cases' order.
                .flatMapSequential(trace -> earlierTurns(trace)
                        .map(turns -> toItem(trace, turns, dataset.type(), caseByTrace.get(trace.id()))),
                        EARLIER_TURNS_CONCURRENCY)
                .collectList()
                .flatMap(items -> addItems(dataset.id(), version.id(), items)))
                .then();
    }

    private Mono<DatasetVersion> addItems(UUID datasetId, UUID baseVersion, List<DatasetItem> items) {
        return datasetItemService.applyDeltaChanges(datasetId, DatasetItemChanges.builder()
                .baseVersion(baseVersion)
                .addedItems(items)
                .build(), false);
    }

    // A trace with no recorded source predates the field and was logged by the application.
    private static boolean isTheApplications(Trace trace) {
        return trace.source() == null || trace.source() == Source.SDK;
    }

    private Mono<List<Trace>> tracesOf(UUID projectId, Set<UUID> traceIds) {
        return traceService.getByIds(List.copyOf(traceIds))
                .filter(trace -> projectId.equals(trace.projectId()))
                .collectList()
                .flatMap(traces -> traces.size() == traceIds.size()
                        ? Mono.just(traces)
                        : Mono.error(new BadRequestException(
                                "Some proposed traces are not in this project, missing '%d'"
                                        .formatted(traceIds.size() - traces.size()))))
                .flatMap(traces -> {
                    // A case is something the user's application handled. What an experiment, the playground or
                    // an optimization run logged says nothing about it, as in the offer's counts.
                    long notTheApplications = traces.stream()
                            .filter(trace -> !isTheApplications(trace))
                            .count();
                    return notTheApplications == 0
                            ? Mono.just(traces)
                            : Mono.error(new BadRequestException(
                                    "Some proposed traces were not logged by the application, count '%d'"
                                            .formatted(notTheApplications)));
                });
    }

    // The last traces of the same thread that ended before this one started, oldest first. One that was still
    // running, or never recorded an end, is a part of the same request and not an earlier turn. Ordered by start
    // time and not by id: a client may set the two apart.
    private Mono<List<Trace>> earlierTurns(Trace trace) {
        if (StringUtils.isBlank(trace.threadId())) {
            return Mono.just(List.of());
        }
        Comparator<Trace> byStart = Comparator.comparing(Trace::startTime).thenComparing(Trace::id);
        // One more than kept: the bound is inclusive, so a trace of no duration would find itself.
        return traceService.find(1, MAX_EARLIER_TURNS + 1, TraceSearchCriteria.builder()
                .projectId(trace.projectId())
                .filters(List.of(
                        new TraceFilter(TraceField.THREAD_ID, Operator.EQUAL, null, trace.threadId()),
                        // Only what the application logged, as for the cases themselves: a run of an experiment
                        // on the same thread was never a turn of the user's conversation. In the query and not
                        // after it, or such runs would take the place of real turns in the page.
                        new TraceFilter(TraceField.SOURCE, Operator.EQUAL, null, Source.SDK.getValue()),
                        new TraceFilter(TraceField.END_TIME, Operator.LESS_THAN_EQUAL, null,
                                trace.startTime().toString())))
                .sortingFields(List.of(SortingField.builder()
                        .field(SortableFields.START_TIME)
                        .direction(Direction.DESC)
                        .build()))
                // Attachments stay references, as on the case's own trace, and are not pulled in as base64.
                .stripAttachments(true)
                .exclude(Set.of())
                .build())
                .map(page -> page.content().stream()
                        .filter(turn -> byStart.compare(turn, trace) < 0)
                        .sorted(byStart)
                        .toList())
                .map(turns -> turns.subList(Math.max(0, turns.size() - MAX_EARLIER_TURNS), turns.size()));
    }

    public void discard(@NonNull UUID datasetId) {
        log.warn("Discarding the dataset of a failed evaluation starter create, dataset '{}'", datasetId);
        datasetService.delete(datasetId);
    }

    /**
     * What an earlier create with this key made, so a retry after a lost answer gets the same set. A key sent with
     * anything else in the request is refused: answering it with the earlier set would hide that nothing was
     * created. The request is compared and not the set, so a set renamed or edited since still answers its own
     * repeat. Once that set is deleted the key is free again.
     */
    public Optional<EvaluationStarterBuild> findCreated(String clientId, @NonNull EvaluationStarterProposal proposal) {
        if (StringUtils.isBlank(clientId)) {
            return Optional.empty();
        }
        String workspaceId = requestContext.get().getWorkspaceId();
        Optional<EvaluationStarterBuild> created = transactionTemplate.inTransaction(READ_ONLY,
                handle -> handle.attach(EvaluationStarterBuildDAO.class).findAcceptedByClientId(workspaceId, clientId));
        if (created.isEmpty()) {
            return created;
        }
        var build = created.get();
        var dataset = datasetService.findByIds(Set.of(build.datasetId()), workspaceId).stream().findFirst();
        if (dataset.isEmpty()) {
            return Optional.empty();
        }
        // A row written before the hash was kept is compared by what it has.
        boolean repeated = build.requestHash() != null
                ? build.requestHash().equals(requestHash(proposal))
                : build.projectId().equals(proposal.projectId())
                        && build.starterId() == proposal.starterId()
                        && dataset.get().name().equals(proposal.name());
        if (!repeated) {
            throw new ClientErrorException("This idempotency key was used for another create",
                    Response.Status.CONFLICT);
        }
        return created;
    }

    // Read as plain maps, whose keys the writer sorts: the same JSON with its keys in another order is a repeat.
    @SneakyThrows(JsonProcessingException.class)
    private static String requestHash(EvaluationStarterProposal proposal) {
        var mapper = JsonUtils.getMapper();
        return DigestUtils.sha256Hex(mapper.writer(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .writeValueAsBytes(mapper.convertValue(proposal, Object.class)));
    }

    public EvaluationStarterBuild recordBuild(@NonNull Dataset dataset, @NonNull EvaluationStarterProposal proposal,
            String clientId) {
        var ctx = requestContext.get();
        String workspaceId = ctx.getWorkspaceId();
        boolean fromCode = proposal.flow() == EvaluationStarterFlow.CODE;
        boolean fromABuild = isFromABuild(proposal.flow());
        UUID id = fromABuild ? proposal.buildId() : idGenerator.generateId();
        // What the set was created with, so the build reads as what exists. Cases written from the code live in
        // the set alone.
        String accepted = JsonUtils.writeValueAsString(fromCode
                ? Map.of("checks", proposal.checks())
                : Map.of("cases", proposal.cases(), "checks", proposal.checks()));
        String requestHash = StringUtils.isBlank(clientId) ? null : requestHash(proposal);

        EvaluationStarterBuild build = transactionTemplate.inTransaction(WRITE, handle -> {
            var dao = handle.attach(EvaluationStarterBuildDAO.class);
            if (!fromABuild) {
                dao.create(id, workspaceId, proposal.projectId(), proposal.flow().getValue(),
                        proposal.starterId().getId(), proposal.harness(),
                        EvaluationStarterBuildStatus.ACCEPTED.getValue(), null, accepted, dataset.id(),
                        ctx.getUserName());
            } else if (dao.accept(workspaceId, id, dataset.id(), accepted) == 0) {
                throw new ClientErrorException("The build is not ready to accept, build '%s'".formatted(id),
                        Response.Status.CONFLICT);
            }
            if (requestHash != null) {
                dao.setClientRequest(workspaceId, id, clientId, requestHash);
            }
            return dao.findById(workspaceId, id).orElseThrow();
        });

        log.info(
                "Created from an evaluation starter, build '{}', starter '{}', flow '{}', dataset '{}', workspace '{}'",
                id, proposal.starterId().getId(), proposal.flow().getValue(), dataset.id(), workspaceId);
        analyticsService.trackEvent(CREATED_EVENT, Map.of(
                "build_id", id.toString(),
                "project_id", proposal.projectId().toString(),
                "dataset_id", dataset.id().toString(),
                "dataset_type", dataset.type().getValue(),
                "starter_id", proposal.starterId().getId(),
                "flow", build.flow().getValue(),
                "harness", proposal.harness(),
                "cases", String.valueOf(proposal.cases().size()),
                "checks", String.valueOf(proposal.checks().size())));
        return build;
    }

    private static EvaluationStarterOffer.State state(boolean dismissed, boolean fewTraces) {
        if (dismissed) {
            return EvaluationStarterOffer.State.DISMISSED;
        }
        if (fewTraces) {
            return EvaluationStarterOffer.State.FEW_TRACES;
        }
        return EvaluationStarterOffer.State.STARTERS;
    }

    // A set the user deleted no longer counts: its starter is offered again.
    private StoredOffer withoutDeletedSets(StoredOffer offer, String workspaceId) {
        if (offer.builds().isEmpty()) {
            return offer;
        }
        Set<UUID> existing = datasetService.exists(
                offer.builds().stream().map(EvaluationStarterBuild::datasetId).collect(Collectors.toSet()),
                workspaceId);
        return offer.toBuilder()
                .builds(offer.builds().stream().filter(build -> existing.contains(build.datasetId())).toList())
                .build();
    }

    @Builder(toBuilder = true)
    private record StoredOffer(@NonNull List<EvaluationStarterBuild> builds, boolean dismissed) {
    }

    private EvaluationStarterBuild findBuild(String workspaceId, UUID id) {
        return transactionTemplate.inTransaction(READ_ONLY, handle -> handle.attach(EvaluationStarterBuildDAO.class)
                .findById(workspaceId, id)
                .orElseThrow(() -> new NotFoundException("Evaluation starter build not found: '%s'".formatted(id))));
    }

    private void validateCases(EvaluationStarterProposal proposal) {
        boolean fromABuild = isFromABuild(proposal.flow());
        if (!fromABuild && proposal.buildId() != null) {
            throw new BadRequestException(
                    "Flow '%s' takes no 'build_id'".formatted(proposal.flow().getValue()));
        }
        if (proposal.flow() == EvaluationStarterFlow.CODE) {
            if (proposal.cases().stream().anyMatch(starterCase -> starterCase.input() == null)) {
                throw new BadRequestException("Each case of flow 'code' needs 'input'");
            }
            return;
        }
        if (fromABuild && proposal.buildId() == null) {
            throw new BadRequestException(
                    "This flow needs 'build_id', flow '%s'".formatted(proposal.flow().getValue()));
        }
        if (proposal.cases().stream().anyMatch(starterCase -> starterCase.traceId() == null)) {
            throw new BadRequestException(
                    "Each case of this flow needs 'trace_id', flow '%s'".formatted(proposal.flow().getValue()));
        }
        requireEachTraceOnce(proposal.cases());
        if (!fromABuild) {
            validatePickedTraces(proposal.starterId(), proposal.cases());
            return;
        }
        EvaluationStarterBuild build = findBuild(requestContext.get().getWorkspaceId(), proposal.buildId());
        if (build.status() != EvaluationStarterBuildStatus.READY
                || !build.projectId().equals(proposal.projectId())
                || build.starterId() != proposal.starterId()) {
            throw new ClientErrorException(
                    "The build is not a ready build of this starter in this project, build '%s', starter '%s'"
                            .formatted(proposal.buildId(), proposal.starterId().getId()),
                    Response.Status.CONFLICT);
        }
    }

    private void validatePickedTraces(EvaluationStarter starter, List<EvaluationStarterCase> cases) {
        if (starter == EvaluationStarter.CORRECT_ANSWER) {
            throw new BadRequestException(
                    "A case from a trace has no expected output to compare with, use flow 'code', starter '%s'"
                            .formatted(starter.getId()));
        }
        if (cases.size() > config.maxCases()) {
            throw new BadRequestException("More cases than a proposal from traces may have, limit '%d'"
                    .formatted(config.maxCases()));
        }
        // The item is made from the trace, so either would be lost without a word.
        if (cases.stream()
                .anyMatch(starterCase -> starterCase.input() != null || starterCase.expectedOutput() != null)) {
            throw new BadRequestException("A case with 'trace_id' takes no 'input' or 'expected_output'");
        }
    }

    // Two cases of one trace would become one item and lose the second case's assertions.
    private static void requireEachTraceOnce(List<EvaluationStarterCase> cases) {
        long traces = cases.stream().map(EvaluationStarterCase::traceId).distinct().count();
        if (traces < cases.size()) {
            throw new BadRequestException("A trace can be a case only once, repeated '%d'"
                    .formatted(cases.size() - traces));
        }
    }

    private void validateChecks(EvaluationStarter starter, List<EvaluationStarterCheck> checks,
            List<EvaluationStarterCase> cases) {
        boolean testSuite = starter.getType() == DatasetType.TEST_SUITE;
        if (!testSuite
                && cases.stream().anyMatch(starterCase -> CollectionUtils.isNotEmpty(starterCase.assertions()))) {
            throw new BadRequestException(
                    "The starter creates a dataset, which keeps no assertions on a case, starter '%s'"
                            .formatted(starter.getId()));
        }
        // An assertion's sentence names its score, so the same one twice on a case would clash.
        Set<String> onTheSet = new HashSet<>();
        for (EvaluationStarterCheck check : checks) {
            if (check.kind() == EvaluationStarterCheckKind.ASSERTION && StringUtils.isNotBlank(check.text())
                    && !onTheSet.add(check.text())) {
                throw new BadRequestException("An assertion is on the set twice, assertion '%s'"
                        .formatted(check.text()));
            }
        }
        for (EvaluationStarterCase starterCase : cases) {
            Set<String> onTheCase = new HashSet<>(onTheSet);
            for (String assertion : ListUtils.emptyIfNull(starterCase.assertions())) {
                if (!onTheCase.add(assertion)) {
                    throw new BadRequestException(
                            "An assertion would be judged twice on one case, assertion '%s'".formatted(assertion));
                }
            }
        }
        for (EvaluationStarterCheck check : checks) {
            switch (check.kind()) {
                case ASSERTION -> {
                    if (StringUtils.isBlank(check.text())) {
                        throw new BadRequestException("An assertion check needs 'text'");
                    }
                }
                case METRIC -> {
                    if (StringUtils.isBlank(check.name())) {
                        throw new BadRequestException("A metric check needs 'name'");
                    }
                    if (testSuite) {
                        throw new BadRequestException(
                                "The starter creates a test suite, which takes assertion checks only, starter '%s'"
                                        .formatted(starter.getId()));
                    }
                }
            }
        }
    }

    // A test suite item is the trace's input alone, as the item service makes it. A dataset item also keeps what
    // the agent answered, as a record and not as the expected output: a starter often picks a trace because that
    // answer was wrong. A turn of a conversation carries the turns before it, or it could not be run on its own.
    private DatasetItem toItem(Trace trace, List<Trace> earlierTurns, DatasetType type,
            EvaluationStarterCase starterCase) {
        Map<String, JsonNode> data = new LinkedHashMap<>();
        JsonNode input = trace.input();
        if (type != DatasetType.TEST_SUITE) {
            if (input != null) {
                data.put(INPUT, input);
            }
            if (trace.output() != null) {
                data.put(RECORDED_OUTPUT, trace.output());
            }
        } else if (input != null && input.isObject()) {
            input.properties().forEach(field -> data.put(field.getKey(), field.getValue()));
        } else if (input != null && !input.isNull()) {
            data.put(INPUT, input);
        }
        if (!earlierTurns.isEmpty()) {
            ArrayNode turns = JsonUtils.getMapper().createArrayNode();
            earlierTurns.forEach(turn -> {
                ObjectNode node = turns.addObject();
                node.set(INPUT, turn.input());
                node.set(OUTPUT, turn.output());
            });
            // An agent that logs its own history under this name keeps it: its input stays as it was sent.
            data.putIfAbsent(EARLIER_TURNS, turns);
        }
        return DatasetItem.builder()
                .id(idGenerator.generateId())
                .source(DatasetItemSource.TRACE)
                .traceId(trace.id())
                .data(data)
                .evaluators(ownEvaluators(starterCase))
                .build();
    }

    private DatasetItem toItem(EvaluationStarterCase starterCase) {
        Map<String, JsonNode> data = new LinkedHashMap<>();
        data.put(INPUT, starterCase.input());
        if (starterCase.expectedOutput() != null) {
            data.put(EXPECTED_OUTPUT, starterCase.expectedOutput());
        }
        return DatasetItem.builder()
                .id(idGenerator.generateId())
                .source(DatasetItemSource.SDK)
                .data(data)
                .evaluators(ownEvaluators(starterCase))
                .build();
    }

    // A case's own assertions run next to the set's, on that case alone.
    private static List<EvaluatorItem> ownEvaluators(EvaluationStarterCase starterCase) {
        return CollectionUtils.isEmpty(starterCase.assertions())
                ? null
                : List.of(TestSuiteAssertionEvaluators.fromAssertions(starterCase.assertions()));
    }

    private EvaluationStarterOffer toOffer(UUID projectId, StoredOffer stored, EvaluationStarterSignals signals) {
        // A row of a starter this version no longer knows has no place in the offer.
        List<EvaluationStarterBuild> builds = stored.builds().stream()
                .filter(build -> build.starterId() != null)
                .toList();
        // The latest build of a starter wins.
        Map<EvaluationStarter, UUID> datasetByStarter = builds.stream().collect(Collectors.toMap(
                EvaluationStarterBuild::starterId, EvaluationStarterBuild::datasetId, (first, second) -> second));
        boolean fewTraces = signals.traces() < config.minTraces();
        // A dismissed project and one with too few traces get no suggestion, and a starter the project already
        // has a set for is not suggested again.
        Map<EvaluationStarter, String> reasons = fewTraces || stored.dismissed()
                ? Map.of()
                : EvaluationStarterRanker.rank(signals).stream()
                        .filter(ranked -> !datasetByStarter.containsKey(ranked.starter()))
                        .collect(Collectors.toMap(EvaluationStarterRanker.Ranked::starter,
                                EvaluationStarterRanker.Ranked::reason, (first, second) -> first,
                                LinkedHashMap::new));
        List<EvaluationStarter> suggested = reasons.keySet().stream().limit(config.maxSuggested()).toList();

        List<EvaluationStarterOption> starters = Stream
                .concat(suggested.stream(),
                        Arrays.stream(EvaluationStarter.values()).filter(starter -> !suggested.contains(starter)))
                .map(starter -> EvaluationStarterOption.builder()
                        .id(starter)
                        .name(starter.getTitle())
                        .group(starter.getGroup())
                        .type(starter.getType())
                        .datasetId(datasetByStarter.get(starter))
                        .suggested(suggested.contains(starter))
                        .reason(reasons.get(starter))
                        .build())
                .toList();
        return EvaluationStarterOffer.builder()
                .projectId(projectId)
                .state(state(stored.dismissed(), fewTraces))
                .traceCount(signals.traces())
                .minTraces(config.minTraces())
                .starters(starters)
                .build();
    }
}
