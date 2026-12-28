---
name: opik-frontend
description: React frontend patterns for Opik. Use when working in apps/opik-frontend, on components, state, or data fetching.
---

# Opik Frontend

Anything that renders goes through Oort, Opik's design system. Before writing or changing UI (components, styles, words, empty and loading states), load the `oort` skill: `.agents/skills/oort/SKILL.md`. Where this skill and Oort disagree on how the UI looks or reads, Oort wins.

## Architecture Decisions

- **Routing**: TanStack Router (file-based)
- **Data fetching**: TanStack Query (never raw fetch/useEffect)
- **State**: Zustand for global, React state for local
- **Components**: shadcn/ui + Radix UI base; which one to use for a job comes from Oort's `components.md`
- **Forms**: React Hook Form + Zod validation

## Critical Gotchas

### Never useEffect for Data Fetching

```typescript
// ❌ BAD
useEffect(() => {
  fetch('/api/data').then(setData);
}, []);

// ✅ GOOD
const { data } = useQuery({
  queryKey: ['data'],
  queryFn: fetchData,
});
```

### Selective Memoization

```typescript
// ✅ USE useMemo for: complex computations, large data transforms
const filtered = useMemo(() =>
  data.filter(x => x.status === 'active').map(transform),
  [data]
);

// ✅ USE useCallback for: functions passed to children
const handleClick = useCallback(() => doSomething(id), [id]);

// ❌ DON'T memoize: simple values, primitives, local functions
const name = data?.name ?? '';  // No useMemo needed
```

### Zustand Selectors

```typescript
// ✅ GOOD - specific selector
const selectedEntity = useEntityStore(state => state.selectedEntity);

// ❌ BAD - selecting entire store causes re-renders
const { selectedEntity, filters } = useEntityStore();
```

### Browser Translation Safety (Google Translate)

Many users auto-translate the page; the translator wraps text nodes in `<font>` elements, so React throws `NotFoundError: removeChild` when it reconciles a **bare dynamic text node** it re-parented. Wrap dynamic/conditional strings in their own element instead of rendering bare text.

```typescript
// ❌ bare dynamic text → crash under translation
<button>{icon}{label}</button>
// ✅ wrap it → React swaps a stable element, stays translatable
<button>{icon}<span>{label}</span></button>
```

For timer-driven text (typewriter/counter), also avoid per-tick `setState` — write into a ref'd node's `textContent` (React never reconciles it), or mark a decorative node `translate="no"`. Ref: [facebook/react#11538](https://github.com/facebook/react/issues/11538) (OPIK-7428, OPIK-7435).

## Layer Architecture

### Shared layers (used by all versions)

`ui → shared` (one-way only)

### Per-version layers

`ui → shared → v1/pages-shared → v1/pages` (one-way only)
`ui → shared → v2/pages-shared → v2/pages` (one-way only)

### Module boundaries

- v1/ CANNOT import from v2/
- v2/ CANNOT import from v1/
- `src/components/` is BLOCKED (old structure, no longer exists)
- After modifying imports: `npm run deps:validate`

### Shared component rules

- Backward-compatible changes only
- Must not be version-aware (use `showProjectSelector={true}` not `isV2={true}`)
- If behavior needs to change, follow `behavior-changes.md` in the `oort` skill. Don't copy the component to get a variant

### Page-owned layout extras

The layout (`v2/layout`) renders what a page declares; the page owns the content.
Declare it on a route in `v2/router.tsx`, never by importing page code into the layout.

- **Breadcrumbs**: `staticData.title` / `param`; a mounted page sets the dynamic name with `useBreadcrumbsStore`.
- **Sidebar extras** (`staticData.sidebar`, type `RouteSidebar` in `types/sidebar.ts`) on the route whose `fullPath` equals the menu item's `path` (the parent route, not its index child that renders the page):
  - `action`: `{ label, permission?, Dialog }`; the sidebar draws the "+" (on hover, and in the collapsed popover) and owns the dialog's open state. `Dialog` gets `projectId` on project routes.
  - `pinned`: `{ entityType, useItems, getLink }`; the sidebar lists the user's pins for that entity under the item. `useItems(ids)` loads `{ id, name }` for the pinned ids, so names stay current and deleted entities drop out.
- **Pins**: `usePinnedEntities(entityType, projectId?)` (`hooks/`) stores only ids in localStorage, per workspace and project. Pages call `pin` / `unpin`; the sidebar only reads.
- `getMenuItems` stays a plain list of `id`, `path`, `icon`, `label` and permissions.
- Keep the config next to the entity in `v2/pages-shared/<entity>/` and reference it from the route.

## State Location Decisions

- **URL state**: filters, pagination, selected items
- **Zustand**: user preferences, cross-component state
- **React state**: form inputs, UI toggles

## Component Structure

```typescript
const Component: React.FC<Props> = ({ prop }) => {
  // 1. State hooks
  // 2. Queries/mutations
  // 3. Memoization (only when needed)
  // 4. Event handlers

  if (isLoading) return <Skeleton />;
  if (error) return <ErrorComponent />;

  return <div>...</div>;
};
```

## Query Patterns

```typescript
// Query with params
const { data } = useQuery({
  queryKey: [ENTITY_KEY, params],
  queryFn: (context) => fetchEntity(context, params),
});

// Mutation with invalidation
const mutation = useMutation({
  mutationFn: updateEntity,
  onSuccess: () => {
    queryClient.invalidateQueries({ queryKey: [ENTITY_KEY] });
  },
});
```

## Reference Files

- [forms.md](forms.md) - React Hook Form + Zod patterns
- [ui-components.md](ui-components.md) - DataTable column types, layout classes, where components live (looks and words: the `oort` skill)
- [responsive-design.md](responsive-design.md) - Tailwind breakpoints vs useIsPhone
- [testing.md](testing.md) - When to test, Vitest patterns
- [code-quality.md](code-quality.md) - Lodash imports, naming, deps:validate
- [performance.md](performance.md) - Bundle optimization, rendering, memoization
- [permissions.md](permissions.md) - `usePermissions()` guard guidance for UI actions
