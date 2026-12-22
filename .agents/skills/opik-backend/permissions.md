# Endpoint Permissions

## When Adding or Modifying Resource Endpoints

Every JAX-RS endpoint the auth filter authenticates (`v1/private`, and the authenticated `v1/internal` resources) needs the right `@RequiredPermissions`. A write without one fails the build (see Enforcement below).

### Check Process

1. **Read the current permissions enum** at `apps/opik-backend/src/main/java/com/comet/opik/infrastructure/auth/WorkspaceUserPermission.java`.

2. **Check if the endpoint's resource already uses `@RequiredPermissions`** on other methods. If sibling methods have permissions, the new endpoint likely needs one too.

3. **Logically match the endpoint's operation to a permission**. Do not rely on naming patterns — reason about what the endpoint does and which permission governs that action:
   - A read/list/get endpoint likely maps to a **view** permission for that domain entity
   - A create/write/log endpoint likely maps to a **create**, **write**, or **log** permission
   - An update/edit/modify endpoint likely maps to an **edit** or **update** permission
   - A delete/remove/purge endpoint likely maps to a **delete** permission
   - An endpoint may map to a permission from a different entity group if it crosses domain boundaries (e.g., annotating from a queue context uses a trace-level annotation permission)

4. **If a logically matching permission exists**, do NOT add it automatically. Instead, inform the user which permission you believe matches and why, then ask for confirmation before adding the `@RequiredPermissions` annotation.

5. **If no matching permission exists**, inform the user:
   - State which resource/operation has no matching permission
   - Note that without one, any workspace member can call it, read-only roles and organization auditors included
   - Ask whether a new permission should be added (see New Permissions below)

### Example

```java
@GET
@Path("/{id}")
@RequiredPermissions(WorkspaceUserPermission.DATASET_VIEW)
public Response getDatasetById(@PathParam("id") UUID id) { ... }
```

### Enforcement

`RequiredPermissionsCoverageArchTest` checks every mutating endpoint (`POST`, `PUT`, `PATCH`, `DELETE`) the auth filter authenticates:

- It declares a non-empty `@RequiredPermissions`, unless it is in `DELIBERATELY_UNGATED`.
- If every permission it declares is one read-only roles hold (`*_VIEW`, `ANNOTATION_QUEUE_RESULTS_EXPORT`), it is in `OPEN_TO_READ_ONLY_ROLES`: a `POST` that only reads, or a write deliberately open to read-only callers.

Each entry in either list is a decision that read-only roles and auditors may call that endpoint, and needs a comment saying why. The test also fails on entries that no longer match an endpoint.

The arch test can't tell whether the permission is the right one. Pin it in a `protectedEndpoints()` table of `ProtectedEndpoint` rows (`api/resources/utils`), one per endpoint, in the resource's test class or in `RequiredPermissionsEndpointsTest`: it checks that the endpoint sends exactly those permissions to Comet, and gets 403 when any of them is denied.

### New Permissions

Comet drops permission names it doesn't know, so an Opik endpoint requiring a new name is open to every member until comet-backend knows it. Add the permission to comet-backend (enum, default roles, a migration for custom roles) and deploy it everywhere before the Opik release that requires it.

### Reference

Full permissions spec: <https://www.notion.so/cometml/Workspace-permissions-and-user-roles-management-2b77124010a380f8b526e7ecb235c419>
