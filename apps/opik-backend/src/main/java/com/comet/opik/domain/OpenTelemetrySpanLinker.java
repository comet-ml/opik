package com.comet.opik.domain;

import com.comet.opik.api.Span;
import com.google.protobuf.ByteString;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * How the OpenTelemetry spans of a batch link to their parents in the same batch. agentgateway sets
 * {@code opik.project_name} and {@code opik.trace_id} on the request span only, not on its upstream-call child span,
 * so a child takes the project and the Opik trace of its ancestors. Parent ids come from the client and can form
 * cycles: every walk is bounded and a span is never linked to itself.
 * <p>
 * An instance holds the links of one project's spans, computed once when a span sets {@code opik.trace_id} or
 * {@code opik.span_id}: such a span moves to another trace or takes another id, so its children must follow it. The
 * links are empty, at no cost, when no span sets either.
 */
final class OpenTelemetrySpanLinker {

    private static final int NO_PARENT = -1;

    private final Set<UUID> overriddenTraceIds;
    private final int[] parentIndexes;
    private final int[] parentsFirst;

    private OpenTelemetrySpanLinker(Set<UUID> overriddenTraceIds, int[] parentIndexes, int[] parentsFirst) {
        this.overriddenTraceIds = overriddenTraceIds;
        this.parentIndexes = parentIndexes;
        this.parentsFirst = parentsFirst;
    }

    /**
     * The project of each span: its own, else the nearest one up its ancestors in the batch, from each ancestor span
     * or else its resource; null when none names one. A span's own project is the one of its existing trace when its
     * {@code opik.trace_id} names one, which the caller resolves. A span with {@code opik.trace_id} whose trace is not
     * stored yet, and no project of its own, keeps the header project, and so do its descendants. The project only
     * comes from data in the request: when two spans of the request carry the same OTel trace and span id and disagree
     * on the project or on the parent, that id names no project, so neither they nor their descendants inherit one. The
     * ancestor index is built only
     * when some spans name a project and others don't; it holds only the spans without a project, and each walked
     * span caches its result, so the batch stays linear.
     */
    static String[] projectNames(List<ParsedOtelSpan> spans) {
        var names = new String[spans.size()];
        boolean anyNamed = false;
        boolean anyUnnamed = false;
        for (int i = 0; i < spans.size(); i++) {
            names[i] = spans.get(i).projectName();
            anyNamed |= names[i] != null;
            anyUnnamed |= names[i] == null;
        }
        if (!anyNamed || !anyUnnamed) {
            return names;
        }
        Map<SpanKey, ParsedOtelSpan> spansWithoutProject = new HashMap<>();
        Map<SpanKey, Optional<String>> resolvedProjects = new HashMap<>();
        Map<SpanKey, ParsedOtelSpan> firstSpanByKey = new HashMap<>();
        Set<SpanKey> conflictingKeys = new HashSet<>();
        for (var span : spans) {
            var key = SpanKey.of(span);
            var first = firstSpanByKey.putIfAbsent(key, span);
            if (first != null && !sameProjectSource(first, span)) {
                conflictingKeys.add(key);
            }
            if (inheritsProject(span)) {
                spansWithoutProject.putIfAbsent(key, span);
            } else {
                resolvedProjects.putIfAbsent(key, Optional.ofNullable(span.projectName()));
            }
        }
        for (var key : conflictingKeys) {
            spansWithoutProject.remove(key);
            resolvedProjects.put(key, Optional.empty());
        }
        for (int i = 0; i < spans.size(); i++) {
            if (names[i] == null) {
                names[i] = nearestProjectName(SpanKey.of(spans.get(i)), spansWithoutProject, resolvedProjects)
                        .orElse(null);
            }
        }
        return names;
    }

    /** A span with no project of its own that is not attached to an existing trace takes its ancestors' project. */
    private static boolean inheritsProject(ParsedOtelSpan span) {
        return span.projectName() == null && span.opikIds().traceId() == null;
    }

    /** Whether two spans carrying the same OTel ids give the same project: the same own project, or the same parent. */
    private static boolean sameProjectSource(ParsedOtelSpan first, ParsedOtelSpan second) {
        if (inheritsProject(first) || inheritsProject(second)) {
            return inheritsProject(first) && inheritsProject(second)
                    && Objects.equals(SpanKey.parentOf(first), SpanKey.parentOf(second));
        }
        return Objects.equals(first.projectName(), second.projectName());
    }

    private static Optional<String> nearestProjectName(SpanKey key, Map<SpanKey, ParsedOtelSpan> spansWithoutProject,
            Map<SpanKey, Optional<String>> resolvedProjects) {
        List<SpanKey> walked = new ArrayList<>();
        Optional<String> projectName = Optional.empty();
        var walkKey = key;
        while (walkKey != null && walked.size() <= spansWithoutProject.size()) {
            var resolved = resolvedProjects.get(walkKey);
            if (resolved != null) {
                projectName = resolved;
                break;
            }
            walked.add(walkKey);
            var span = spansWithoutProject.get(walkKey);
            walkKey = span == null ? null : SpanKey.parentOf(span);
        }
        for (var walkedKey : walked) {
            resolvedProjects.put(walkedKey, projectName);
        }
        return projectName;
    }

    static OpenTelemetrySpanLinker of(List<ParsedOtelSpan> spans) {
        Set<UUID> overriddenTraceIds = new HashSet<>();
        boolean spanIdOverridden = false;
        for (var span : spans) {
            var opikIds = span.opikIds();
            if (opikIds.traceId() != null) {
                overriddenTraceIds.add(opikIds.traceId());
            }
            spanIdOverridden |= opikIds.spanId() != null;
        }
        if (overriddenTraceIds.isEmpty() && !spanIdOverridden) {
            return new OpenTelemetrySpanLinker(Set.of(), null, null);
        }
        // Two spans carrying the same OTel trace and span id leave their children's parent unknown, so the children
        // take no parent in the batch rather than one picked by order
        Map<SpanKey, Integer> indexBySpanKey = HashMap.newHashMap(spans.size());
        for (int i = 0; i < spans.size(); i++) {
            indexBySpanKey.merge(SpanKey.of(spans.get(i)), i, (first, duplicate) -> NO_PARENT);
        }
        // A span with its own opik.trace_id keeps it, so only the others take a parent in the batch
        var parentIndexes = new int[spans.size()];
        for (int i = 0; i < spans.size(); i++) {
            parentIndexes[i] = NO_PARENT;
            var span = spans.get(i);
            var parentKey = SpanKey.parentOf(span);
            if (span.opikIds().traceId() == null && parentKey != null) {
                var parentIndex = indexBySpanKey.get(parentKey);
                if (parentIndex != null && parentIndex != NO_PARENT && parentIndex != i) {
                    parentIndexes[i] = parentIndex;
                }
            }
        }
        return new OpenTelemetrySpanLinker(overriddenTraceIds, parentIndexes, parentsFirst(parentIndexes));
    }

    /**
     * The span indexes ordered so that each parent comes before its children, by walking up each chain first. A
     * parent cycle is cut where the walk meets a span it has already ordered.
     */
    private static int[] parentsFirst(int[] parentIndexes) {
        var order = new int[parentIndexes.length];
        var ordered = new boolean[parentIndexes.length];
        var chain = new int[parentIndexes.length];
        int next = 0;
        for (int i = 0; i < parentIndexes.length; i++) {
            int depth = 0;
            for (int index = i; index != NO_PARENT && !ordered[index]; index = parentIndexes[index]) {
                ordered[index] = true;
                chain[depth++] = index;
            }
            while (depth > 0) {
                order[next++] = chain[--depth];
            }
        }
        return order;
    }

    /** The valid {@code opik.trace_id} values of the batch. */
    Set<UUID> overriddenTraceIds() {
        return overriddenTraceIds;
    }

    /**
     * The converted spans, in the same order, with each span without its own {@code opik.trace_id} moved into the
     * Opik trace of its parent in the batch, under that parent. Parents are linked before their children, so an
     * ancestor's trace reaches every descendant.
     * <p>
     * A child is not linked to a parent whose Opik id more than one span of the batch carries, as two spans sharing
     * an {@code opik.span_id} can: the child of the first would become an ancestor of the second, a parent cycle that
     * span tree builders walking down from a root would follow forever. Such a child keeps the parent its own OTel
     * ids give it.
     */
    List<Span> link(List<Span> opikSpans) {
        if (parentIndexes == null) {
            return opikSpans;
        }
        Set<UUID> seenIds = HashSet.newHashSet(opikSpans.size());
        Set<UUID> sharedIds = new HashSet<>();
        for (var span : opikSpans) {
            if (!seenIds.add(span.id())) {
                sharedIds.add(span.id());
            }
        }
        var linked = new ArrayList<>(opikSpans);
        for (int index : parentsFirst) {
            var parentIndex = parentIndexes[index];
            if (parentIndex == NO_PARENT) {
                continue;
            }
            var parent = linked.get(parentIndex);
            var span = linked.get(index);
            if (sharedIds.contains(parent.id())) {
                continue;
            }
            if (!parent.traceId().equals(span.traceId()) || !parent.id().equals(span.parentSpanId())) {
                linked.set(index, span.toBuilder().traceId(parent.traceId()).parentSpanId(parent.id()).build());
            }
        }
        return linked;
    }

    private record SpanKey(ByteString traceId, ByteString spanId) {

        static SpanKey of(ParsedOtelSpan span) {
            return new SpanKey(span.span().getTraceId(), span.span().getSpanId());
        }

        static SpanKey parentOf(ParsedOtelSpan span) {
            var parentSpanId = span.span().getParentSpanId();
            return parentSpanId.isEmpty() ? null : new SpanKey(span.span().getTraceId(), parentSpanId);
        }
    }
}
