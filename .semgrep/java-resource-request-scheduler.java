// Fixtures for java-resource-request-scheduler.yaml. Run with:
//   semgrep test --config .semgrep/java-resource-request-scheduler.yaml .semgrep/java-resource-request-scheduler.java
//
// Semgrep's own annotations drive the assertions: a rule-id comment above a line marks one the
// rule MUST flag, and the negative form marks one it must NOT.
class JavaResourceRequestSchedulerFixtures {

    // ---------------------------------------------------------------------------
    // ACCEPTED — the chain records the request scheduler.
    // ---------------------------------------------------------------------------

    Response fullRequestContext() {
        // ok: resource-context-without-request-scheduler, resource-chain-without-context, resource-chain-not-started-on-request-scheduler
        return service.find(id)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
    }

    Response snapshotRequestContext() {
        // ok: resource-context-without-request-scheduler, resource-chain-without-context, resource-chain-not-started-on-request-scheduler
        return service.find(id)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> AsyncUtils.setRequestContext(ctx, ctxSnapshot))
                .map(found -> Response.ok(found).build())
                .block();
    }

    Response schedulerThenPartialContext() {
        // ok: resource-context-without-request-scheduler, resource-chain-without-context, resource-chain-not-started-on-request-scheduler
        return service.find(id)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> Offload.originalOn(ctx, Offload.virtualThreads())
                        .put(RequestContext.WORKSPACE_ID, workspaceId))
                .block();
    }

    void asyncResponse() {
        // ok: resource-context-without-request-scheduler, resource-chain-without-context, resource-chain-not-started-on-request-scheduler
        service.next(id)
                .transform(Offload::resumeOriginal)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> Offload.originalOn(ctx, Offload.virtualThreads()))
                .subscribe(asyncResponse::resume);
    }

    // ---------------------------------------------------------------------------
    // REJECTED — the chain never records the request scheduler.
    // ---------------------------------------------------------------------------

    Response manualContext() {
        // ruleid: resource-context-without-request-scheduler
        return service.find(id)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> ctx.put(RequestContext.WORKSPACE_ID, workspaceId))
                .block();
    }

    Response partialOverload() {
        // ruleid: resource-context-without-request-scheduler
        return service.find(id)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, userName, workspaceId))
                .block();
    }

    Response noContext() {
        // ruleid: resource-chain-without-context
        return service.find(id).block();
    }

    void noContextSubscribe() {
        // ruleid: resource-chain-without-context
        service.next(id).subscribe(asyncResponse::resume);
    }

    Response recordedButNotStartedThere() {
        // ruleid: resource-chain-not-started-on-request-scheduler
        return service.find(id)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
    }
}
