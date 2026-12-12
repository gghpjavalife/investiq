# Step 5A Portfolio Holdings results

## Backend

- Spring Boot 3.5.7, Java 21.0.13.1
- Maven `clean test`: 9 tests, 0 failures, 0 errors
- REST contract tests passed for calculation success and validation rejection.
- Framework-independent calculation tests passed for:
  - Signed equity/trading positions
  - Gross and net exposure
  - P&L and return percentage
  - Input order preservation
  - Missing numeric values
  - Mutual-fund P&L
  - The Python allocation fixture: 316 gross exposure, 280 invested,
    516 portfolio value, 56 P&L

No JPA entity or Turso repository was added.

## Frontend

- Angular 22.3.1 production build passed.
- Vitest: 3 test files, 4 tests, 0 failures.
- Portfolio feature uses lazy routing, NgRx actions/reducer/effects/selectors,
  Angular Material, CDK-compatible table infrastructure, and IndexedDB.
- The API and IndexedDB services remain separate from NgRx.

## Python parity

The migration characterization was checked against the real GGHP project at
`C:\Users\GuruswamyChinnaKrish\PycharmProjects\WH_AI`.

Verified behaviors include ticker normalization, missing-value handling,
signed P&L, absolute gross exposure, mutual-fund P&L, allocation, input-order
preservation, and zero-denominator behavior.

Rounding is implemented with `BigDecimal`; exact parity against all Python
float edge cases and browser/IndexedDB behavior remains to be characterized
through a dedicated fixture suite.
