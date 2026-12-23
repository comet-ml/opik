# UI Components

How the UI looks and reads is decided by Oort, Opik's design system: `.agents/skills/oort/SKILL.md`. Use it for which component fits a job, button styles, colors, type, spacing, dark theme and words. This file keeps only the engineering facts Oort doesn't cover.

## DataTable Column Types

```typescript
import { COLUMN_TYPE, ROW_HEIGHT } from "@/types/shared";

// Available types
COLUMN_TYPE.string      // Text data
COLUMN_TYPE.number      // Numeric data
COLUMN_TYPE.time        // Date/time data
COLUMN_TYPE.duration    // Duration data
COLUMN_TYPE.cost        // Cost data
COLUMN_TYPE.list        // Array data
COLUMN_TYPE.dictionary  // Object data
COLUMN_TYPE.numberDictionary  // Feedback scores
COLUMN_TYPE.category    // Category/tag data
```

## Layout Classes

```css
.comet-header-height      /* 48px header */
.comet-sidebar-width      /* sidebar width */
.comet-content-inset      /* content padding */
.comet-custom-scrollbar   /* custom scrollbar */
.comet-no-scrollbar       /* hide scrollbar */
```

## Custom CSS Class Prefix

Always use `comet-` prefix for custom classes:

```typescript
className="comet-table-row-active"
className="comet-sidebar-collapsed"
```

## Component Placement

- **Reusable**: `shared/`
- **Page-specific**: Same folder as parent component
- **Low-level UI**: `ui/`
