# Step 5B Portfolio Dashboard

## Scope

The Dashboard reuses the Portfolio calculation response and Portfolio NgRx
state. Invested value is included in the existing portfolio summary rather than
calculated by a separate dashboard module.

No Apache ECharts dependency was added because it was not already available;
allocation is presented with a reusable accessible CSS-based allocation list.

## Validation

- Backend Maven `clean test`: 9 tests, 0 failures, 0 errors.
- Angular production build: passed.
- Angular Vitest suite: 4 test files, 5 tests, 0 failures.
- Dashboard route is lazy-loaded.
- The Dashboard reuses Portfolio IndexedDB, NgRx, and calculation state.
- Loading, empty, error, and stale-local-data states are represented.
