# GGHP to InvestIQ UI/UX Parity

## Status and evidence

**Overall status: PARTIAL.** This is a source-based parity update with shell,
Portfolio state-layout work, and disconnected broker-configuration controls;
it is not evidence of full screen parity.

The Python reference was inspected read-only. Evidence includes `README.md`,
`AUDIT.md`, `app.py`, `src/application/dashboard.py`,
`src/core/constants.py`, shared UI helpers, and the Home, Cart, Equities,
Analysis, and Settings UI modules. Python was not launched. No `.env` or
credential contents, production databases, browser databases, or external
services were accessed.

The Python application was not launched because its broker authentication,
remote market-data and AI requests, notifications, and order-placement
actions cannot be guaranteed side-effect-free. No GGHP reference screenshots
were available. InvestIQ has been captured in fresh Playwright contexts at
1440x900 and 390x844. Generated screenshots use a visible synthetic-fixture
watermark and mocked loopback API responses; the local image files are
intentionally excluded from Git as generated artifacts. Comparison against
GGHP images remains **BLOCKED**; no screen is marked PASS without reference
evidence.

The implementation priority supplied with the task ended after
“Portfolio / Positions / Explore /”. This checkpoint implements the shell
and records the remaining gaps; it does not initialize new application
features or infer a missing priority order.

## Turso research integration

InvestIQ has a backend-only, opt-in read adapter for GGHP's existing
`equity_scanner_meta`, `equity_scanner_features`, and `equity_ai_theses`
tables. It uses GGHP's `ALL_NSE_BSE` active-batch
pointer and parameterized `SELECT`/bounded `LIMIT` statements over Turso's
Hrana HTTP pipeline. It does not create tables, alter schemas, perform writes,
or expose database credentials to Angular.

Verified table contracts:

| Table | Columns used |
| --- | --- |
| `equity_scanner_meta` | `universe_key`, `active_batch_id`, `published_at_ist`, `total_symbols`, `stats_json` |
| `equity_scanner_features` | `batch_id`, `universe_key`, `instrument_key`, `ticker`, `exchange`, `sector`, `is_fno`, `ltp`, `change_pct`, `adx_14`, `choppiness_14`, `piotroski_f`, `altman_z`, `promoter_pledge_pct`, `positive_checks`, `horizon_tag`, `return_1d_pct`, `return_1m_pct`, `return_3m_pct`, `is_locked`, `row_payload_json`, `updated_at` |
| `equity_stock_enrichment` | `enrichment_key`, `enrichment_json`, `fetched_at` |
| `equity_ai_theses` | `thesis_key`, `instrument_key`, `thesis_json`, `created_at` |

Action, horizon, positive-check, gate, F&O, and return fields are applied only
when a matching active-batch row exists. GGHP rules are reused: Horizon
`REJECT`, a failed JEV decision, or fewer than 8 positive checks is
`TRIM / EXIT`; 8–11 checks are `WATCH`; passed `STRONG BUY`/`ADD` is
`ADD / STRONG BUY`; passed `BUY` is `BUY`. Missing or failed research remains
`NOT RATED` or unavailable rather than being inferred. Turso is currently not
configured in the InvestIQ process environment, so live retrieved-data
validation remains blocked until `TURSO_PRIMARY_DB_URL` and `TURSO_AUTH_TOKEN`
are safely supplied to the backend process.

## Reference shell and design inventory

The source composition root is `src/application/dashboard.py`. It renders the
shared header, a bordered workspace, conditional page content, and the footer.
The header and footer are defined in `src/ui/header.py`,
`src/ui/footer.py`, and `src/ui/helpers.py`.

| Area | Python reference evidence | InvestIQ current behavior | Status |
| --- | --- | --- | --- |
| Brand | GGHP shield, “GGHP”, “Governed Growth & Hedged Portfolios”, “Governed multi-broker portfolio companion”, and green LIVE badge from `ui/helpers.py` | Shell now uses the same copy and a responsive shield/brand lockup. The SVG/icon treatment and animation have not been compared in a browser. | PARTIAL |
| Header actions | User settings action; AI insights and JEV guardrails badges with explanatory popovers; optional sidebar Sign out when login is required | The gold User Settings action, AI/JEV disclosures, and required OIDC sign-in/out controls remain. The redundant technical authentication badge is removed; the existing secure access gate and surfaced authentication errors remain. | PARTIAL; exact screenshot comparison remains unavailable. |
| Primary navigation | Segmented Portfolio, Positions, Explore, Cart controls; Cart label includes a count when non-empty | The four primary labels and selected-state styling are present; Cart displays its account-scoped count only when non-empty. The extra Angular-workspaces disclosure is removed because it has no active Python equivalent. Its route definitions and feature implementations remain intact and directly addressable. | PARTIAL |
| Explore navigation | Equities, Debts, F&O, Mutual Funds subtabs, shown only while Explore is selected | The same labels are present. Debts and F&O show the reference “Coming soon.” state; existing Angular Mutual Funds behavior is retained. | PARTIAL |
| Theme | `.streamlit/config.toml` selects a light base, while `gold_theme_css()` sets the app surface to `#0B1220`, gold to `#C9A227` / `#E6B800`, and soft gold to `rgba(201,162,39,.16)`. The content width is 1260px. | Global Angular Material surface tokens and the shell use those source values. Component-level differences and screenshot comparison are not yet verified. | PARTIAL |
| Layout | Gold-bordered, 14px-radius header/workspace panels; main content max-width 1260px; responsive adjustments near 900px and 640px | Matching shell dimensions and breakpoints are implemented. Angular feature pages still have independently styled content. | PARTIAL |
| Footer | “GGHP · Private session” and “Informational only; not investment advice.” | Both captions are present in the workspace footer. | PARTIAL |

Reference details to preserve during later work:

- The main background is a radial gold glow over `#0B1220`; primary bordered
  panels use a gold border and a dark vertical gradient.
- The main content is 1260px maximum width, with 4rem top padding, 2.4rem
  bottom padding, 1.25rem side padding at the 900px breakpoint, and narrower
  padding at 640px.
- Main navigation controls are 48px high and Explore subtabs are 44px high.
  Their border, selected, hover, and focus colors are defined in
  `_render_header_tabs()` in `dashboard.py`.
- Brand typography, icon colors, card borders, responsive behavior, and
  reduced-motion behavior are in `gold_theme_css()` and
  `brand_lockup_html()` in `ui/helpers.py`.
- The Angular shell uses inline SVGs instead of the reference Material
  Symbols font. This is a known visual approximation, not exact icon parity.

## Screen and workflow inventory

### Portfolio / Home

- **Python reference:** `src/application/dashboard.py` (`_show_workspace`,
  `_render_workspace_account_context`) and `src/features/home/workspace.py`.
- **Verified conditional hierarchy:** `_show_login` renders the shared header,
  workspace navigation, broker connection content, and footer without the
  Portfolio metrics or holdings tabs. `_show_workspace` renders account
  context, then `render_home_workspace`, then the footer; the connected home
  workspace places summary metrics before the thesis action and allocation
  tabs. Angular now follows these separate disconnected and connected trees.
- **Expected layout and controls:** In the connected state, a broker status
  badge, optional signed-in profile name, Auto toggle, Refresh button, and
  disconnect/switch-account action appear above sync timestamps and
  conditional refresh diagnostics. Four metrics follow: Invested, Total
  portfolio, Available cash, and Combined P&L. Holdings use tabs for
  Equities, Trading, Mutual Funds, and F&O; the tab labels include allocation
  percentages.
- **Conditional states:** Disconnected broker notice; empty equity/trading/
  funds messages; unsupported/unclassified F&O message; missing or failed
  refresh data; cached/last-successful values; and, when there are holdings or
  cash, the Portfolio AI Thesis action. A thesis can show portfolio health,
  top-three concentration, cash deployment, sector exposure, and an action
  plan; “Add Suggested Rebalance Orders to Cart” stages suggestions only.
- **Angular current:** `/dashboard` is the Portfolio workspace. It uses the
  existing broker catalogue and defaults to its first broker without starting
  authentication. The broker status, saved-configuration flag, vault
  availability, and authorization readiness come from the backend catalogue;
  the page does not infer credential readiness. The prior conflicting
  Upstox messages shared a generic backend `NOT_CONFIGURED` message (“app
  credentials or callback”) and a separate `configurationSaved` message,
  even when credentials were saved but the installation callback was missing.
  The disconnected view now distinguishes: no credentials saved (only when
  the backend confirms vault availability and no saved configuration),
  credentials saved but callback unavailable, complete configuration awaiting
  authorization, connected, expired, failed, and configuration status
  unavailable. It never tells users to re-enter saved credentials. Connect is
  enabled only for backend-confirmed saved configuration, available encrypted
  storage, valid authorization configuration, explicit consent, and retryable
  connection states; an in-progress authorization cannot be duplicated. When
  a supported broker has no saved configuration, the
  disconnected Dashboard now renders the same broker-specific credential
  fields and help from the shared definitions used by Settings. Secret fields
  are masked by default; values remain component-memory only, are cleared on
  broker/account changes and after save, and are submitted only to the existing
  broker configuration API after stored local consent and vault availability
  are rechecked. A saved configuration suppresses inline entry and is reused
  for Connect/Reconnect. The Dashboard exposes the existing secure Connect /
  Reconnect action only when saved configuration, encrypted credential
  availability, consent, supported-provider method, and backend authorization
  readiness are confirmed. It dispatches the existing broker NgRx action,
  does not receive OAuth tokens, and treats callback feedback as pending until
  the backend reports connection status. In a backend-reported connected state,
  it hides broker selection and enables manual Refresh and Disconnect. A successful
  callback acknowledgement remains pending while status is unconfirmed, but is
  hidden once the backend-confirmed broker state becomes connected; callback
  error text remains visible with the existing refresh diagnostics.
  Auto-refresh defaults on for a new local session and remains an explicit
  toggle. A newly verified connection with no saved sync snapshot gets one
  initial read-only sync even when Auto is off. When a saved snapshot is
  restored on page load, the existing Dashboard scheduler checks every
  60 seconds during weekdays and NSE market hours, skips in-flight work, and
  pauses outside market hours and during the 23:55–01:30 IST settlement window.
  Normal errors retry on the next 60-second cycle; HTTP 423 uses a fixed
  10-minute cooldown, extended to the settlement-window end when the 423 occurs
  during that window. There is no exponential progression or consecutive-failure
  threshold. Manual Refresh bypasses the automatic cooldown and settlement
  gates; disconnect disables Auto and stops polling. Successful Upstox, Zerodha, and
  Dhan sync responses include a backend-calculated combined holdings summary.
  The Java summary remains holdings-only: Total portfolio is gross holdings
  exposure plus the separately returned, non-null available cash. If cash is
  missing, the UI reports Not synced rather than treating it as zero.
  Invested value and combined P&L use the existing Portfolio calculation and
  all four metric cards use the source's two-decimal rupee presentation.
  The cash card remains unavailable until supplied by a broker sync result.
  Four holdings tabs show allocation and safe empty/unsupported
  states. The Equity table uses the GGHP Home labels (`TICKER`, `ACTION`,
  `WEIGHT %`, `P&L`, `RETURN %`, `1D %`, `1M %`, `3M %`, `LTP`, `AVG COST`,
  `MKT VALUE`, `HORIZON`, `TECH SCORE`, `GATE WHY`, `AI REVIEW`). Trading and
  Mutual Fund tabs use their own reference column labels. Exchange badges are
  shown only when the broker response supplies a recognized exchange. F&O
  eligibility is shown only when the Turso scanner row supplies it.
  Verified research fields now provide action, 1D/1M/3M returns, horizon,
  positive technical checks, gate explanation, and AI review when available.
  Missing or mismatched records remain unavailable; the UI does not infer them.
  The table is left-aligned with compact 0.55rem body spacing, GGHP-style
  0.72rem uppercase headers, numeric/technical filters, exchange and F&O
  badges, technical-score bars, action/gate colors, and horizontal overflow.
  Copy page, CSV, Add to Cart, sorting, filtering, row selection, pagination,
  and records-per-page controls remain in the existing Dashboard.
- **Portfolio visual alignment update:** The existing Dashboard now presents
  its filter controls in a dedicated header row, groups the Add to cart toolbar,
  horizontally scrollable table, and pagination/export footer in one GGHP-style
  card, uses content-sized columns, renders the technical score with a muted
  track and gold-to-green fill, and keeps Portfolio AI Thesis full-width like
  the active Python rendering. A genuine connected Python Portfolio was
  inspected at 67% browser zoom; the available Python view was not at either
  requested reference viewport. The workspace still contains only watermarked
  synthetic captures at 1440x900 and 390x844, so exact screenshot parity at
  those dimensions remains unverified.
- **Research-data dependency:** Python Home matches holdings to the active
  `equity_scanner_features` batch and reads `batch_id`, `universe_key`,
  `instrument_key`, `ticker`, `exchange`, `sector`, `is_fno`, `ltp`,
  `change_pct`, `spread_pct`, `volume`, `turnover_20d`, `adx_14`,
  `choppiness_14`, `piotroski_f`, `altman_z`, `promoter_pledge_pct`,
  `positive_checks`, `horizon_tag`, `return_1d_pct`, `return_1m_pct`,
  `return_3m_pct`, `is_locked`, `row_payload_json`, and `updated_at`.
  Gate decisions and technical indicators are nested in
  `row_payload_json.decision` and `row_payload_json.features` respectively.
  Cached company enrichment additionally reads
  `equity_stock_enrichment.enrichment_key`, `enrichment_json`, and
  `fetched_at`. InvestIQ now has a read-only backend adapter for the active
  scanner batch and cached AI thesis rows. Live read verification and the
  nine-holding fixture/classification checks use no browser credential values.

  ### Verified active table dependencies

  The live Turso database currently exposes 10 existing tables/views. GGHP source
  inspection distinguishes:

  - **Direct Portfolio dependencies: 3** — `equity_scanner_meta`,
    `equity_scanner_features`, and `equity_stock_enrichment`.
  - **Indirect scanner/research dependencies: 7** — `daily_equity_history`,
    `equity_fundamentals`, `equity_live_pulse`, `equity_pipeline_leases`,
    `equity_ai_theses`, `equity_universe`, and `pipeline_jobs`.
  - **Other-workspace-only tables/views: 0** among the live table set; the
    remaining nine-list is shared by scanner, enrichment, or portfolio paths.
  - **Unused/legacy tables in the live table set: 0 verified**; no table in the
    live inventory was identified as both unused and unreachable.

  The active Portfolio path reads `ALL_NSE_BSE` from
  `equity_scanner_meta`, then bounded feature rows from
  `equity_scanner_features`, Stage 3 cached enrichment from
  `equity_stock_enrichment`, and cached AI thesis metadata from
  `equity_ai_theses`. The live adapter now joins symbol and exchange and uses
  instrument-key identity for matching. It also carries `batch_id`,
  `published_at_ist`, and feature `updated_at` metadata.

  ### Live nine-holding verification

  The authorized read-only check used active batch
  `20261211_153211_997231`, published `2026-12-11 15:32:12.015+05:30`. It
  returned all nine target symbols. The Java JEV precedence mapping verified:

  | Holding | Live/verified action | Research basis |
  | --- | --- | --- |
  | BSE | BUY | 14 positive checks, 0.94 relative volume, short + long horizon |
  | GRSE | BUY | Live rule-derived result; no saved tier string is trusted |
  | COFORGE | TRIM / EXIT | Persisted JEV `passed=false` |
  | FORCEMOT | Source-derived result | Live positive/check, rvol, horizon, and passed decision |
  | UJJIVANSFB | Source-derived result | Live snapshot fields |
  | SUZLON | Source-derived result | Live snapshot fields |
  | SMLMAH | Source-derived result | Live snapshot fields |
  | SBC | Source-derived result | Live horizon/passed precedence |
  | POLYCAB | Source-derived result | Live passed/positive precedence |

  The previous Java mismatch was caused by forwarding persisted `STRONG_BUY`
  tiers directly and treating them as `ADD / STRONG BUY`. InvestIQ now applies
  GGHP's `map_jev_signal` precedence: JEV/horizon/positive checks reject first,
  positive counts 12–14 map to BUY where applicable, 8–11 map to WATCH,
  `STRONG BUY` requires 15 positives or the GGHP 14-positive/1.20 relative-volume/
  short-long exception. `BSE` is therefore BUY and `COFORGE` is TRIM / EXIT.

  The live snapshot predates the current session and must not be presented as
  fresh if an older batch is not re-published. Missing or mismatched exchange/
  instrument identities remain unavailable rather than inferred.

  ### Verified research lifecycle

  The first research-loss boundary was in the Angular broker snapshot merge:
  a partial equity response could replace an account-matched `VERIFIED`
  holding with `NO_RECORD` or omitted enrichment. The merge now preserves the
  prior verified row unless the incoming row supplies a newer verified batch;
  older verified rows are not replaced by missing or failed research.
  `LOOKUP_FAILED` remains distinct from `NO_RECORD`, and Turso configuration
  absence is reported as `LOOKUP_FAILED` rather than a missing record.

  Verified enrichment now survives cash/other feed failures, partial refresh,
  recalculation, account-scoped IndexedDB snapshots, and browser reload. The
  account identifier remains the snapshot boundary; a different broker account
  cannot reuse another account's research.

  Actual runtime verification at 2026-12-14 01:12 IST showed the backend
  started on port 8080 with Turso environment inheritance. The browser session
  was disconnected and displayed Angel One as Not Configured, so live Upstox
  holdings and research fields could not be claimed from browser evidence.

  ### Portfolio visual correction

  The connected Dashboard table presentation was corrected within the existing
  component: the table uses a 14px GGHP-style base, compact 0.55rem/0.8rem
  rows, left-aligned header/data cells, the source column widths, explicit
  exchange/F&O badges, Python-style signal/gate colors, and a 14px-radius
  horizontal-scroll container. Table controls now follow the Python footer
  structure: Add to Cart and selection count on the left, pagination in the
  center, records-per-page in the middle-right, and Copy/Download actions on
  the right.

  Synthetic InvestIQ screenshots remain the only rendered desktop/mobile
  evidence available in this workspace. Exact visual parity with Python GGHP
  cannot be claimed from those files because live/reference comparison images
  are not present. The existing GGHP source CSS establishes the implemented
  proportions and table behavior; remaining visual gaps require direct
  side-by-side screenshots of the same connected data state.

  Playwright server diagnosis completed successfully at the harness level:
  Maven test-compile completed, the loopback broker provider started, and both
  isolated Spring applications reached their HTTP ports. The Playwright runner
  still did not reach test execution within the available timeout after the
  web-server process was launched; no application behavior was changed for this
  harness blocker.

  ### NOT RATED regression

  The recent `NOT RATED` regression occurred after partial broker refresh merge:
  Angular called the generic `/api/v1/portfolio/calculate` fallback for merged
  holdings, but the calculation request did not carry exchange or nested
  enrichment. The Java response then returned holdings without verified research,
  and the Dashboard correctly fell back to `NOT RATED`. Turso lookup and JEV
  precedence were not changed. The fix preserves exchange and enrichment in
  the recalculation request and response; broker snapshots, IndexedDB restoration,
  and the Dashboard now retain verified fields. Missing records, lookup failures,
  stale research, and genuine `NOT RATED` classifications are represented as
  separate states rather than silently conflated.

  ### Portfolio table visual verification

  Synthetic desktop and mobile screenshots were captured after the table styling
  correction at 1440×900 and 390×844. The desktop capture shows the compact
  toolbar, left-aligned holdings table, exchange badge, horizontal table
  overflow, full-width AI Thesis control, and GGHP footer placement. The mobile
  capture shows a two-column metric grid and compact connected broker controls.
  These are synthetic-fixture captures, not live-broker or Python GGHP reference
  images. Pixel-perfect and source-screen comparison remain blocked until the
  existing GGHP reference images are compared directly.
- **Interactions implemented:** Search and numeric min/max column filters,
  sortable supported columns, row selection, 10/25/50/100 pagination, Copy
  page, and Download CSV for filtered rows. Copy uses the browser clipboard
  with a document-copy fallback; CSV downloads carry a UTF-8 BOM and retain
  formula-injection protection. Rows expand into the Python Home detail
  categories: Position & Risk, Technicals & Gate, Fundamentals, and Options &
  News. Only saved/calculated fields are populated; unsupported research data
  is explicitly unavailable rather than fetched or inferred. Add to cart
  writes selected Equity or Trading holdings as research-only snapshots
  through the existing account-scoped
  `ResearchWorkspaceService`/`PERSONAL_DATA_STORE`; new rows start at quantity
  zero and existing Cart quantities are preserved on refresh. Unsupported
  asset types are skipped. Portfolio AI Thesis uses the existing backend
  Gemini workflow and session cache. Its payload includes normalized symbols,
  broker-position quantity/LTP, and total portfolio value from the existing
  calculated exposure plus synced cash. A result previews GGHP's ADD budget
  (cash capped at 5% of portfolio value and split across ADD actions) and
  whole-share ADD/TRIM quantities. The explicit Cart action stages eligible
  rows through the existing account-scoped service; duplicate/unsafe entries
  are skipped, existing rows are preserved, and no order is submitted.
  Connected broker diagnostics display only existing NgRx broker state; sync
  errors are scoped by broker and shown separately from broker-catalogue
  errors.   Manual refresh dispatches the existing broker sync action and
  persists a successful account-scoped snapshot through the existing
  Portfolio storage service. Failed syncs do not overwrite the last saved
  holdings. Upstox equity price enrichment uses the official V3 LTP endpoint
  used by the active Python `MarketQuoteV3Api` workflow and resolves V3 quote
  rows by `instrument_token` when response map keys are symbols. Failed-request
  diagnostics expose HTTP status, endpoint path, allow-listed non-sensitive
  query values, and a validated provider error code only; instrument keys,
  response bodies, and authorization headers are excluded. Failed equity feeds
  remain distinct from a successful empty holdings response in the Portfolio UI.
- **Control-level implementation and evidence:**

  | Control | Safe Angular behavior | Python evidence | Verification | Remaining blocker |
  | --- | --- | --- | --- | --- |
  | Broker selection, consent, Connect and credential guidance | Settings and disconnected Portfolio share one provider-specific field definition. Portfolio accepts credentials only in memory and submits to the existing secure configuration API after local scope, stored consent, and vault checks; successful save clears values. Saved configurations are reused. Status copy is composed from backend-confirmed `configurationSaved`, `credentialStorageAvailable`, `authorizationAvailable`, and connection state, avoiding the generic credential-or-callback message when the credentials are already saved. Connect/Reconnect is gated by saved configuration, vault availability, supported OAuth method, backend readiness, consent, and retryable connection state. Secrets are not placed in NgRx or browser storage; API responses expose status only. | `src/application/dashboard.py::_render_broker_connection` and `_render_broker_credential_field`; `BROKER_FIELD_GUIDES`; `ui/user_settings.py` | Focused Angular: 42/42; full Angular: 147/147; production build: PASS; isolated loopback Playwright: 9/9; `git diff --check`: PASS. Component tests cover all four configurable broker forms and missing configuration, unavailable vault, saved OAuth credentials with callback missing, authorization-required, connected, expired, failed, loading, and connecting states. No Java files changed in this task, so Java tests were not rerun. | Angel One configuration can be saved but its OAuth/read-only workflow is unavailable. Live-provider callback behavior has not been verified. |
  | Connected account, Auto, Refresh, Disconnect | Backend reports verified provider profile identity where available, attempted and last-success timestamps, per-feed outcome/HTTP/retry diagnostics, and the next retry time. The UI masks the account identifier. Manual Refresh and Disconnect reuse existing NgRx/API flows. Auto defaults on for a new local session; a verified new connection without a saved snapshot triggers the Python-equivalent initial sync even when Auto is off. The existing scheduler checks every 60 seconds during NSE market hours, skips in-flight requests, and pauses for settlement. Non-423 errors retry on the regular cadence; HTTP 423 applies a fixed 10-minute cooldown, extended only through an overlapping settlement window. Manual Refresh bypasses automatic cooldown/settlement gates. Feed successes merge independently; failed feeds retain last-good values only when the account identity matches. Full network failures preserve last-good data and update attempt/retry metadata. Snapshots and non-sensitive metadata use account-scoped IndexedDB; full snapshots require a verified account identifier. | `src/application/dashboard.py::_initialize_session`, `_complete_broker_login`, `_render_workspace_account_context`, `_request_broker_refresh`, `_polling_sequence`, `_record_broker_refresh_backoff`, `_is_nse_market_hours_ist`, `_is_nightly_settlement_window`, `_logout` | Maven clean verify: 175 tests, 0 failures, 1 skipped (isolated temporary vault). Angular: 142/142. Production build: PASS. Isolated Playwright: 9/9, including security and synthetic connected Portfolio flow. Focused tests cover default/toggle/cadence/cooldown/settlement/recovery/cleanup and fixed backend cooldown. | Only synthetic loopback OAuth/provider data was used. Mutual-fund feeds are explicitly unsupported by the current Java adapters; live provider behavior remains unverified. |
  | Metrics | Invested/P&L use existing backend-calculated portfolio totals; Total portfolio and Available cash use broker sync data only. All four cards use the source's two-decimal INR presentation; missing cash/total remain “Not synced.” | `src/features/portfolio/metrics.py::calculate_allocation`, `src/features/home/workspace.py::render_home_dashboard` | Dashboard fixtures verify server-calculated values and four cards; Playwright verifies synthetic cash/holdings. | The contract includes a mutual-fund feed, but current Java adapters do not normalize it. F&O remains unavailable from the connected broker adapter. |
  | Portfolio AI Thesis | Existing Gemini backend and User Settings/one-request key paths are unchanged. Eligibility now matches the active workspace: any supported synchronized holdings or positive broker cash enables the action; no provider request occurs until the user clicks it. | `src/features/home/workspace.py::_render_home_equity_pipeline_bar`, `_render_portfolio_thesis_result`, `_add_suggested_rebalance_orders`; `src/features/home/equity_portfolio.py::home_rebalance_add_budget`, `home_rebalance_order_quantity` | Dashboard tests cover non-equity/cash eligibility and the existing missing-key prompt/cart behavior; Playwright verifies the action is available after a mocked holdings refresh without invoking AI. | No live Gemini verification. Java holdings do not provide Python company/exchange/scanner detail metadata, so staged Cart rows use the available ticker and saved price. |
  | Holdings tabs and row expansion | Equity, Trading, Mutual Funds, and F&O states are retained. Expanded rows expose the four source-matched detail tabs and render only fields in the current saved/calculated contract. | `src/features/home/workspace.py::_render_home_holdings_content`; `src/features/analysis/holdings.py::_set_home_holding_tabs`; `src/features/equities/scan_table.py::detail` | Dashboard test verifies expansion, detail tabs, available market value, unavailable research fields, and row selection remains independent. Playwright verified expand/tab interactions. | Technical indicators, gate rationale, fundamentals, analyst consensus, news, and AI review are absent from the Portfolio API/IndexedDB contract. |
  | Selection and Cart | Per-row/select-all and Portfolio AI Thesis actions feed the same account-scoped research-only Cart service. Thesis suggestions use verified Python whole-share rules; existing entries remain unchanged and no order execution is available. | `src/features/equities/scan_table.py` row-selection and `add_to_cart` callbacks; `src/features/home/workspace.py::_add_suggested_rebalance_orders` | Angular tests cover whole-share formulas, duplicate and invalid quantities, existing Cart preservation, IndexedDB-backed writes, account-scope changes, AI failure, and navigation count updates. The current full Playwright suite verifies broker refresh but does not exercise Thesis-to-Cart. | Cart detail/company metadata unavailable from the current Java holdings contract remains a parity gap. |
  | Filtering, sorting, pagination | Text/numeric filters, supported-column sorting, and 10/25/50/100 page sizes operate on the current tab. | `src/features/equities/scan_table.py` table filter/sort/pager handlers | Existing Dashboard tests cover filtering, sorting, pagination; Playwright checked ticker filtering and paging. | Research-only fields cannot be sorted/filtered when the API does not provide their values. |
  | Copy and CSV | Copy uses current-page rows; CSV uses filtered rows, formula-safe cells, and UTF-8 BOM. Clipboard failure reports an error if both browser and document paths fail. | `src/features/equities/scan_table.py` `copy` and `csv` handlers | Dashboard tests cover clipboard fallback and BOM; Playwright verified clipboard feedback and downloaded CSV contents. | Browser permission policy can still deny clipboard access; UI surfaces this failure. |
  | Loading, empty, error, stale | Existing NgRx loading/error states, empty tab messages, stale saved-holdings message, and per-feed diagnostics remain visible. Successful feeds update independently; failed feeds retain last-good values only for a matching verified account. Account-scoped snapshots restore sync metadata and holdings after reload; an unidentified account stores metadata only and cannot reuse an identified account's data. | `src/application/dashboard.py::_polling_sequence` and `_render_workspace_account_context` | Angular effect/storage tests cover partial and total feed failure, network 423 backoff, account identity rejection, reload restoration, and disconnect clearing. Full unit/build/Maven/Playwright results are recorded above. | When a provider cannot verify account identity, its full snapshot is intentionally not persisted or merged across syncs. No live-provider failure behavior has been exercised. |
- **Upstox holdings and quote correction:** The active Python adapter calls
  `PortfolioApi.get_holdings(api_version="2.0")`, then enriches prices through
  `MarketQuoteV3Api.get_ltp`. Java now uses the documented
  [`/v3/market-quote/ltp` endpoint](https://upstox.com/developer/api-documentation/ltp-v3/)
  and matches V3 quote rows by `instrument_token`. Request and response keys
  follow GGHP's trim, uppercase, and colon-to-pipe normalization. Synthetic
  regression tests cover successful and empty holdings responses, holdings and
  quote HTTP 400, sanitized diagnostics, last-good retention, and account
  isolation. The live 400 was caused by the string-URI overload double-encoding
  the instrument separator (`%7C` became `%257C`); the client now passes the
  encoded `URI` directly, and the regression asserts the documented `%7C`
  encoding. One explicitly requested live read-only sync before this fix
  returned HTTP 400 from `/v3/market-quote/ltp` with provider code `UDAPI1087`
  (invalid instrument key); cash, trading, and account-profile feeds succeeded,
  but that sync returned no holdings. No second provider request was made, so
  post-fix live behavior remains unverified.
- **Gaps:** User Settings owns non-sensitive broker-profile choices and the
  storage-consent preference in account-scoped IndexedDB. Missing broker
  credentials can be entered in disconnected Portfolio or Settings; neither
  form persists secrets in IndexedDB, NgRx, localStorage, or sessionStorage.
  Contact details,
  provider credentials, and OAuth tokens persist only with explicit consent
  through the existing encrypted vault, which is enabled only in local mode.
  Configuration update, per-provider removal, and consent withdrawal are
  supported. Angel One and custom broker authentication/sync remain
  unavailable. Provider profile identity and per-feed diagnostics are now
  modeled for the supported Java adapters, but are only verified with synthetic
  responses; adapter-specific mutual-fund feeds remain unsupported.
  The implemented Upstox, Zerodha, and Dhan HTTP flows have mock coverage only;
  no live-provider parity is claimed.
  Research-only columns such as daily/monthly performance, technical scores,
  gate reasons, AI review, fund identifiers and NAV dates are absent from the
  Angular saved-holdings contract and are shown as unavailable, not fabricated.
  Portfolio AI Thesis is implemented with mocked provider coverage, but live
  Gemini and broker behavior remain unverified. Java holdings omit Python
  company/exchange/scanner metadata used for detailed Cart rows. Disconnected rendering now omits
  connected-only metrics, thesis action, and holdings tabs. Connected
  empty rendering includes account controls, four metrics, thesis action, tabs,
  and the source-matched empty message. Connected holdings rendering adds the
  saved-holdings table, row expansion, and source-matched detail category tabs.
- **Portfolio integration configuration and readiness:**

  | GGHP setting/contract | Verified Python use | InvestIQ mapping and status |
  | --- | --- | --- |
  | Upstox, Zerodha, Angel One, Dhan credential fields | Per-user broker credentials are collected in User settings and saved only with explicit sensitive-storage consent (`ui/user_settings.py`, `services/user_settings.py`). They are not read from a general broker environment-variable set. | Settings and disconnected Portfolio share the same provider definitions. Portfolio submits in-memory-only values through the existing configuration API after validating local scope, saved consent, and vault availability. Non-sensitive preferences are account-scoped in IndexedDB; contact details, secrets, and OAuth tokens use the existing encrypted local vault and are not returned as credentials. No Python values were read or copied. |
  | `UPSTOX_REDIRECT_URI` | Configures the Upstox OAuth callback (`core/config.py`); API key/secret are supplied to its adapter separately. | The callback remains server-configured; saved Upstox credentials supply app credentials to the existing OAuth client. Redirect configuration is not editable in Angular. |
  | `OAUTH_CREDENTIAL_ENCRYPTION_KEY`, `WEALTH_HOME_OAUTH_DB`, `WEALTH_HOME_DB_ENCRYPTION_KEY` | Protect Python-owned OAuth/user-settings storage (`core/config.py`, `security/credentials.py`, `services/database.py`). | Not reused or migrated. InvestIQ's local-only vault uses its separate `INVESTIQ_BROKER_VAULT_KEY_BASE64`; key provisioning and loss implications are documented in [Security foundation](../architecture/SECURITY_FOUNDATION.md). |
  | `UPSTOX_ANALYTICS_TOKEN` | Separate Upstox market-data/enrichment token used by scanner and background data services; it is not the broker account OAuth token. | No live provider is registered for Portfolio enrichment. Do not substitute it for broker authentication. |
  | `DYNAMIC_BROKER_ALLOWED_HOSTS` | Operator allowlist for custom broker hosts (`core/config.py` and dynamic broker adapter). | Java has a URI/path validation policy but no enabled custom-broker client or deployed operator allowlist. |
  | `GEMINI_API_KEY` and per-user AI provider configuration | GGHP Portfolio Thesis uses Gemini and user/provider configuration (`features/home/workspace.py`, `ui/user_settings.py`). | InvestIQ registers only its fixture AI provider; no live Portfolio Thesis client/configuration is active. No key was read or used. |
  | `TURSO_PRIMARY_DB_URL`, `TURSO_AUTH_TOKEN` | Python shared market-data persistence settings (`core/config.py`, `services/cloud.py`); not the source for browser-local personal holdings. | InvestIQ uses a backend-only Hrana read adapter in `portfolio/repository/HttpTursoResearchRepository`. Credentials never reach Angular. The process environment currently has neither value, so live reads are unavailable. |

  The current process environment was checked by variable name only: no
  expected broker, encryption-key, `UPSTOX_ANALYTICS_TOKEN`, `GEMINI_API_KEY`,
  or Turso configuration was present. Values were not read. The vault is
  disabled by default and fails startup if explicitly enabled without its
  configured key. Live provider integration remains unverified: provider OAuth
  client configuration and an authorized account token are unavailable.
  Read-only Upstox, Zerodha, and Dhan requests are implemented and covered
  with mocked responses only. Do not treat mock coverage or the vault alone
  as proof of live provider parity.

  **Validation for the connected Portfolio update:** pending targeted Java,
  Angular, production-build, and isolated Playwright runs. Provider tests use
  synthetic data and mocked HTTP responses only; no live broker or AI calls
  are used.

  The Java broker API is protected and owner-resolved.   OAuth authorization,
  token exchange, and supported refresh flows for Upstox, Zerodha, and Dhan
  use the encrypted local vault. Saved settings are reusable across sessions
  in the same account-scoped browser store; credentials remain backend-only.
  The HTTP read-only client retrieves provider
  data for those three brokers; payload normalization and Portfolio
  calculations continue through the existing adapters/services. Mocked tests
  cover the supported HTTP requests and safe failures. Angel One and custom
  broker synchronization remain unavailable, and no live provider behavior
  or callback assumptions have been verified.
- **Synthetic screenshot evidence (local, not committed):** Existing baseline
  captures were taken before the inline disconnected credential form was
  introduced. The earlier capture sessions used a mocked local session, broker
  catalogue, and portfolio calculation at 1440x900 and 390x844 for
  disconnected, connected-empty, and connected-holdings states; no actual
  broker was contacted. The local images carry the visible watermark
  “SYNTHETIC FIXTURE | NOT A REAL BROKER CONNECTION” and are excluded from Git
  as generated artifacts. In each viewport the document width stayed within
  the viewport; at 390px the holdings table stays inside its horizontal-scroll
  container (334px viewport, 3240px table content).
- **Visual / interaction validation:** The current full Angular suite passes
  (29 files, 122 tests), and the production build passes with component-style
  warnings (Dashboard 7.94 kB; Settings 5.96 kB against the 4 kB warning
  threshold). The focused isolated Portfolio broker Playwright spec passes
  (2/2), covering missing-configuration fields/security and the existing
  synthetic Upstox authorization/status/read-only-refresh workflow. Services
  use dedicated loopback ports 4300 and 8180–8182; no live broker or external
  provider was contacted. A separate earlier Playwright interaction run
  covered filters, paging, row details, selection, research-only Cart write,
  copy, and CSV download. No GGHP reference screenshot is available, so exact
  visual parity is not verified.
- **Status:** PARTIAL.

### Positions

- **Python reference:** `src/application/dashboard.py`
  (`_render_header_tabs`, `_render_asset_workspace`); the top-level Positions
  selection maps to `AppTab.TRADES`, which currently displays “Coming soon.”
- **Angular current:** `/trading` is an existing fixture-backed Trading
  Research feature, not the reference placeholder.
- **Gaps:** The current screen is functionally richer but is not the current
  Python Positions workflow. Do not remove the Angular research feature; any
  consolidation requires a separate product decision.
- **Visual / interaction validation:** Not compared.
- **Status:** PARTIAL.

### Explore — Equities

- **Python reference:** `src/application/dashboard.py`,
  `src/features/equities/workspace.py`, `src/features/equities/scanner.py`,
  `src/features/equities/pipeline.py`, and `src/features/equities/scan_table.py`.
- **Expected layout and controls:** A disconnected-broker notice when
  applicable; delayed-public-price/source disclosures; a stock-universe
  selector for all NSE+BSE, NSE, BSE, portfolio holdings, or individual
  stocks; a stock multi-select when the individual-stock choice is active;
  Stage 0–4 controls with counts, status, timestamps, progress, and
  availability rules; scanner results and conditional warnings.
- **Stage 2 controls:** An edit popover contains On toggles and thresholds
  for minimum price, maximum spread, minimum daily volume, minimum ADX,
  maximum choppiness, minimum Piotroski score, minimum Altman Z-score, and
  maximum promoter pledge. A required-history-bars control and explanatory
  automatic short-/long-term classification rules are also shown.
- **Table and conditional content:** The custom table supports sorting,
  paging, selected rows, column filters, presets, row selection/detail
  enrichment, refresh, and add-to-cart events. Conditional content includes
  cache freshness, missing provider/snapshot messages, Stage failures,
  market-regime notices, missing-data warnings, selected-stock options/news/
  analyst details, AI thesis actions, and a high-confidence shortlist with
  cart selection.
- **Angular current:** `/equities` defaults to holdings in the existing
  account-scoped Portfolio state and requests only matching published scanner
  rows. If no holdings match, it shows an explicit empty state rather than
  loading the full catalog. All NSE+BSE, NSE, BSE, individual-stock, and
  choose-universe options are available on request. The results workspace
  presents five source-derived stages, the four Python quick-filter predicates
  (All Passed, Ready for AI, High-Volume Breakouts, Long-Term Compounders),
  expandable column filters with Clear Filters, signal sorting, page
  selection, pagination, copy/CSV export, and existing Cart integration. The
  table includes exchange/F&O badges, verdict, horizon, technical score,
  fundamental grade, price, 1D/1M/3M returns, relative volume, RSI, and JEV
  gate information. Stage 4 remains explicitly user-triggered, per-equity,
  and restricted to selected rows passing Stage 2 with technical features.
  Published Piotroski values feed the Long-Term Compounders predicate.
  Individual Stage 4 failures and confidence-ranked thesis results are
  retained; only HIGH-confidence BUY / STRONG_BUY results can be added through
  the existing account-scoped Cart. `/explore/mutual-funds` continues to use
  the shared Coming Soon view; standalone `/mutual-funds` remains.
- **Remaining gaps:** InvestIQ consumes only the existing published snapshot;
  it does not recreate Python's live market-data acquisition, manual
  history-sync, configurable Stage 2 gates, provider/cache progress, detailed
  option/news/analyst enrichment, or cancellation controls. Source stage
  counts are limited to fields present in the published snapshot. Python and
  InvestIQ have not been compared side-by-side using authoritative Explore
  screenshots, and no live broker, Turso write, or AI inference was performed
  for passive loading.
- **Local persistence readiness:** Concurrent first-use object-store creation
  for Portfolio, Settings, Cart, and watchlists is now serialized per
  authenticated IndexedDB database. Account-scoped storage remains separate;
  focused regression coverage exercises simultaneous reads on a new database.
- **Rendered evidence:** A Chromium Playwright workflow verified the empty
  Portfolio default, explicit NSE row loading, quick/column filters, and
  horizontal scrolling at 1440×900 and 390×844. Captures are saved under
  `frontend/test-results/` from a mocked loopback catalog/row fixture; they
  demonstrate the actual Angular rendering but are not Python-reference
  images or proof of data parity. The test reported one pass; the runner then
  remained active during test-server teardown and was stopped.
- **Status:** PARTIAL.

### Explore — Debts and F&O

- **Python reference:** `src/application/dashboard.py`
  (`_render_asset_workspace`) displays “Coming soon.” for both selections.
- **Angular current:** New `/debts` and `/derivatives` routes share a minimal
  “Coming soon.” component; the Risk route remains separate and is not
  relabelled as F&O.
- **Gaps:** No visual comparison; the new message is only source-level
  behavior parity.
- **Status:** PARTIAL.

### Explore — Mutual Funds and Home Mutual Funds tab

- **Python reference:** The Explore Mutual Funds selection currently displays
  “Coming soon.”; the Home holdings tab can show broker-reported fund rows or
  an empty/import guidance message, with invested/current value, P&L, return,
  allocation, and “Not rated” fields.
- **Angular current:** `/mutual-funds` supports local manual holdings and
  valuation.
- **Gaps:** Angular adds functionality not present in the current Explore
  route; parity for the Home summary/table/empty states is not established.
  Retain the current Angular feature while documenting the route distinction.
- **Status:** PARTIAL.

### Cart

- **Python reference:** `src/features/cart/workspace.py`,
  `src/features/cart/row.py`, and `src/features/equities/scan_table.py`.
- **Verified source behavior:** Cart identity is uppercase ticker; duplicate
  scanner additions refresh the saved row/config snapshot without replacing
  the edited quantity. Portfolio rows carry the source action and suggested
  quantity (including the 25%-of-holding TRIM rule). Quantities are safe whole
  shares, with sells capped at the recorded whole-share holding when known.
  The percentage stepper appears only while selling a known holding. View
  details, per-item review, remove, and “Check out all” are available; review
  is informational and never submits a broker order. Estimates use the saved
  row price, and totals are omitted when price/currency is unavailable or
  currencies differ. Python Cart itself has no sort/filter, column chooser,
  selection, pagination, copy, or CSV controls.
- **Angular current:** `/watchlists-cart` reuses `GghpDataTableComponent<T>`
  with those unsupported table controls hidden. It retains the existing
  account-scoped IndexedDB, stages full published-scanner and portfolio
  snapshots where provided, preserves duplicate edits, supports the
  whole-share and sell-percentage steppers, saved-price estimates/details,
  per-item review, remove, and review-all. Portfolio TRIM quantity and
  exchange-based INR classification follow the source row rules. Stale reads
  and UI results are discarded after the verified storage account changes.
- **Visual evidence / gaps:** The active Python app displayed an empty Cart
  (Cart count 0; broker disconnected), so only the empty-state rendering was
  available for direct comparison. Nonempty Python row visuals and detail
  content could not be captured without adding data to the reference session;
  that was intentionally not done. InvestIQ was also verified with one genuine
  published scanner row from batch `20261214_094728_485941` (ZENSARTECH): add,
  expand details, quantity increase/decrease with estimate recalculation,
  review-only summary, reload persistence, and removal back to the original
  empty state all worked. Desktop (1440x900) and mobile (390x844) Cart views
  were captured from the rendered Angular app; the mobile table uses internal
  horizontal scrolling and the document has no horizontal overflow. No AI,
  broker, or trading action was triggered. These Angular screenshots do not
  establish populated-row visual parity with Python. InvestIQ's account-scoped
  persistence differs from Python's Streamlit session-local state by design.
  Angular also retains the existing watchlist section, which is not part of
  Python's Cart workspace.
- **Status:** PARTIAL.

### User settings

- **Python reference:** `src/ui/user_settings.py`
  (`_settings_dialog`, `render_user_settings`).
- **Expected layout and controls:** Medium dialog; explanatory storage/error/
  feedback text; Profile, Brokers, and AI providers tabs; profile name, email,
  country code, ten-digit phone, validation and delivery guidance; broker
  registry/configuration; AI provider/model configuration; sensitive-storage
  consent and privacy warning; save/cancel actions and success/error states.
- **Angular current:** `/settings` reuses the existing Settings component in a
  centered medium-dialog layout with the source tab order and profile fields,
  optional email, country-code selector, exact ten-digit validation, broker
  expanders/help, AI provider/model editor, masked credential fields with
  visibility controls, consent, and save/error/success states. Non-sensitive
  preferences remain account-scoped in IndexedDB. Profile values are
  session-only without consent and use `/api/v1/settings/profile` plus the
  existing encrypted vault after consent in local mode. The server verifies the
  expected authenticated scope; the Python Profile name has no maximum-length
  or character rule, so Angular and Java now accept names beyond the former
  200-character Java limit. Sensitive fields are not persisted to NgRx or
  IndexedDB, and credential status responses do not include saved keys.
- **Gaps:** Callback URL is explanatory/read-only because the Java callback is
  installation-managed, while Python can expose an editable callback setting.
  Custom providers use an explicit Custom OpenAI-compatible option and provider
  name field rather than accepting arbitrary text in the provider selector.
  Encrypted profile persistence is local-mode-only. Exact visual parity and live
  provider behavior remain unverified because no Python Settings screenshot or
  safe live-provider setup was available. Angel One OAuth/sync remains
  unsupported.
- **Status:** PARTIAL.

### Broker selection and connection

- **Python reference:** `src/application/dashboard.py`
  (`_render_broker_connection`, `_render_workspace_account_context`) and
  `src/ui/user_settings.py`.
- **Expected layout and controls:** When disconnected, broker-selection
  dropdown, configured/missing-configuration messages, credential fields with
  secret masking, callback URL guidance, credential review/save handoff,
  broker-specific connect actions, OAuth callback/cancel/error states, and
  pending/success states. Custom read-only broker connections have a
  session-only bearer-token input. Connected state exposes status, refresh,
  Auto, disconnect/switch, last-sync and diagnostics.
- **Angular current:** `/settings` owns reusable broker configuration and
  explicit consent; disconnected `/dashboard` renders missing broker fields
  from those same definitions and reuses saved configuration without exposing
  it. `/brokers` shows safe configured/authorization status and routes users to
  Settings. Existing OAuth and read-only sync services are wired for Upstox,
  Zerodha, and Dhan. Angular OIDC remains app authentication, not broker login.
- **Gaps:** Angel One/custom OAuth and sync, callback/runtime behavior against
  live providers, and full Python diagnostics are unverified. Any live broker
  validation requires separately authorized credentials; no live call was
  made for this implementation.
- **Status:** PARTIAL.

### AI Insights and JEV guardrails

- **Python reference:** `src/ui/header.py`, `src/application/dashboard.py`
  (`_render_analysis_setup_dialog`, `_show_approved_trades`),
  `src/features/analysis/panel.py`, and `src/features/home/workspace.py`.
- **Expected controls and states:** Header AI/JEV badges and explanatory
  popovers; provider/model/key setup dialog; analysis run/cancel/configuration
  states; scoped or portfolio analyses; summary, time/provider/model,
  strengths/warnings/suggestions, candidate table, selectable JEV rules,
  evaluation log, approved-trade review, and no-candidate/error states.
- **Angular current:** `/intelligence` uses fixtures; `/risk` performs a
  deterministic assessment. Neither reproduces provider setup, real analysis
  results, the Python audit log, or the portfolio thesis workflow.
- **Gaps:** Provider setup and real model requests are absent by design in
  this migration baseline. Do not call live AI services during UI parity
  checks. JEV settings/rules and content need explicit workflow mapping.
- **Status:** PARTIAL.

### Risk alerts, Notifications, and Market Exit

- **Python reference:** `src/application/dashboard.py` risk-monitoring path.
  Market Exit warnings can appear conditionally for positions below the 3-ATR
  boundary. Configured WhatsApp/email delivery may be attempted, and the
  Market Exit action can place a live broker order.
- **Angular current:** `/notifications` has a local preference/manual preview
  flow; `/risk` has a deterministic assessment. No order placement is
  available in Angular.
- **Gaps:** Python alert delivery, high-water/ATR state, and actionable
  Market Exit controls are not parity-tested. The Python order action is
  safety-sensitive and was not launched or exercised. No notifications or
  order actions may be enabled as part of this visual shell task.
- **Status:** BLOCKED for runtime and interaction comparison; PARTIAL for
  source-level UI inventory.

### Market Data and other Angular-only routes

- **Python reference:** No standalone Market Data screen was found in the
  reviewed navigation. Market-data freshness/provider information is embedded
  in scanner and connected-workspace states. The Python UI also has no
  separate standalone watchlist page matching Angular's route.
- **Angular current:** `/market-data`, `/portfolio`, `/watchlists-cart`, and
  other feature routes remain available through the “Other InvestIQ
  workspaces” disclosure.
- **Gaps:** These are additional Angular workspaces without a one-to-one
  Python screen. Their presence in the extra-route disclosure is a temporary
  compatibility affordance, not a reference design element. Reconcile them
  only after the remaining migration priorities are supplied.
- **Status:** BLOCKED for direct screen parity where no Python screen exists.

## Source-verified inventory and functional mapping

This supplement records the routed and conditional UI found in the current
Python source, plus its current InvestIQ counterpart. The Python entry point is
`app.py` → `src/application/dashboard.py::main`; the workspace router is
`_show_login()` / `_show_workspace()` and `_render_asset_workspace()`.
`src/core/constants.py` defines the parent workspaces as Portfolio, Positions,
Explore, and Cart; Explore has Equities, Debts, F&O, and Mutual Funds subtabs.
`AppTab.HOME` is the internal name for Portfolio, and `AppTab.TRADES` is the
internal name for Positions. The old navigation aliases in
`LegacyAppNavigation` are compatibility mappings, not additional active
screens.

| Python surface / source | Controls, conditional UI, and state | InvestIQ mapping and evidence | Parity / missing behavior |
| --- | --- | --- | --- |
| **Application shell, auth, header, footer** — `src/application/dashboard.py::main`, `_show_login`, `_show_workspace`, `_render_header_tabs`; `src/ui/header.py`; `src/ui/footer.py`; `src/core/constants.py` | Optional sign-in page when `require_login` is enabled; otherwise a session login/workspace path. Header has brand, User settings, AI insights and JEV guardrails explanatory popovers, and optional sign-out. Four parent tabs; the four Explore subtabs appear only while Explore is selected. Cart count is derived from `stock_cart`. Footer has private-session and informational-only captions. Selected parent/subtab is held in `_app_navigation_control` / `_app_explore_navigation_control`; old navigation strings are normalized. | Angular shell preserves the four main workspaces and retains other feature routes separately. Browser authentication is the server-managed OIDC/BFF flow; Java exposes `/api/v1/auth/session` and `/csrf`. | **PARTIAL.** Shell copy and general structure exist; icon treatment, exact dimensions, responsive behavior, and disclosures are not fully image-compared. Python OIDC and Angular BFF are not interchangeable authentication implementations. |
| **Portfolio / Home — disconnected** — `src/application/dashboard.py::_show_login`, `_render_broker_connection` | Introductory broker guidance; broker selector; missing/configuration notices; credential inputs (secret fields masked); field help popovers and broker setup links; “Review and save credentials”; disabled connect buttons until required values exist; callback URL and pending/error/cancel/success query-parameter states. Settings consent controls whether confidential values persist. State includes selected broker, credential form keys, pending OAuth fields, callback query parameters, and login error. | `/dashboard` uses the backend catalogue for status and configuration readiness, shows User Settings guidance, and dispatches the existing NgRx OAuth action only for supported providers when encrypted-vault consent, saved configuration, and backend authorization readiness are confirmed. Callback returns to `/dashboard`; the page reports that status is being checked and waits for backend status rather than claiming success. `/brokers` retains the same secure connection flow. | **PARTIAL / live connection intentionally unverified.** Upstox, Zerodha, and Dhan have mocked OAuth/sync coverage; Angel One credential/TOTP and custom-operator connections remain unavailable. No live broker was contacted. Do not equate app OIDC with broker authentication or infer credentials are ready from a broker catalogue. |
| **Portfolio / Home — connected** — `src/application/dashboard.py::_render_workspace_account_context`, `_polling_sequence`; `src/features/home/workspace.py::render_home_workspace`, `render_home_dashboard`, `_render_home_holdings_content` | Broker badge and optional account profile; Auto toggle; Refresh; disconnect/switch-account action; sync timestamp, pause message, refresh diagnostics, errors with last-successful data retained. Four metrics: Invested, Total portfolio, Available cash, Combined P&L. Holdings tabs: Equities, Trading, Mutual Funds, F&O; each has data-specific empty or unsupported states. Equity and trading rows can expose research/detail controls. Portfolio AI Thesis is conditional on holdings/cash; results include summary, concentration, cash guidance, sector exposure, action plan, and a button to stage suggested quantities in Cart (not submit orders). State includes `token`, `broker_state`, `broker_name`, `balance`, `equity_holdings`, `portfolio`, `mutual_funds`, `last_sync`, `home_broker_auto_refresh`, error/backoff fields, scanner cache, and thesis cache. | Angular `/dashboard` uses backend-reported connection and sync state, preserves the last successful snapshot per verified broker identity, and exposes the existing Portfolio AI Thesis control/result/error states. Thesis eligibility includes supported holdings or available cash; existing portfolio calculations are used and suggestions can be staged explicitly in the account-scoped research Cart, never submitted as orders. Auto-refresh defaults on in a new local session, performs an initial read-only sync after a verified connection when no saved snapshot exists, and then checks at the Python 60-second cadence during weekdays/NSE market hours. It skips in-flight refreshes, pauses during settlement, and applies the fixed 10-minute HTTP 423 cooldown (extended to settlement end only when 423 occurs during settlement); there is no exponential retry count. Manual Refresh bypasses automatic cooldown/settlement gates. Disconnect and verified account-scope changes stop polling. Manual refresh reports masked account identity, attempted/last-success timestamps, and per-feed diagnostics; partial feed failures retain matching account last-good data. Account-scoped snapshots and metadata restore after reload; full snapshots require a verified account identifier. Focused Angular tests cover defaults, immediate enable, exact cadence, 423 cooldown/settlement, recovery, timer cleanup, partial/total failure, identity mismatch, reload, and disconnect behavior. The backend 423 test verifies that provider Retry-After metadata does not extend the GGHP fixed cooldown. | **PARTIAL.** Synthetic workflow and state behavior are verified; no live provider was contacted. Current Java adapters mark mutual-fund feeds unsupported, and Angel One/custom sync is unavailable. Python company/exchange/scanner Cart metadata and rendered reference comparison remain unverified. Do not change authoritative financial calculations to imitate presentation. |
| **Positions** — `src/application/dashboard.py::_render_asset_workspace`; connected position content is in `src/features/home/workspace.py::_render_home_holdings_content` | Selecting Positions currently renders “Coming soon.” The Home → Trading holdings tab is a separate surface: broker open positions, stock-specific research where supported, “Other positions are shown without stock-specific research,” and an empty message. Position data comes from `adapter.fetch_positions` on a broker sync, not from a standalone Positions page. | `/positions` is a minimal Coming Soon route; `/trading` is an existing fixture-backed Trading Research page with a fixed sample request and no execution. Java `/api/v1/trading/research` and `/quantity-validation` are not the Python Positions page. | **PARTIAL.** Primary Positions placeholder and Home Trading holdings have distinct semantics; Trading Research must not be presented as a faithful Positions migration. |
| **Explore — Equities** — `src/features/equities/workspace.py::render_equities_workspace`; `src/features/equities/scanner.py::render_market_scanner` / `render_market_research`; `src/features/equities/pipeline.py::render_equity_pipeline`; `src/features/equities/scan_table.py::show_scan_table` | Broker-data warning when applicable; exchange/universe selector (all NSE+BSE, NSE, BSE, portfolio holdings, or individual stocks); symbol picker; refresh stock list; manual daily-history sync; scan action; asynchronous progress/cancel/error; Stage 0–4 statuses, counts, timestamps and stage-specific disabled rules. Stage 2 has eight configurable gates, On toggles, thresholds, required history bars and automatic investment classification guidance. The custom result table has sort, page, selected rows, column filters/presets, refresh, detail/enrichment, and Add-to-Cart interactions. Conditional states include provider/cache availability, Stage failures, stale data, market regime, missing fields, options/news/analyst detail, explicit AI thesis, shortlist selection, and high-confidence add-to-cart actions. State spans `market_{scope}_scan_*`, `_equity_pipeline_state`, cached scanner snapshots/features and persisted gate settings. | Angular `/equities` NgRx feature dispatches scanner and Stage 0–4 actions, displays stage status/result rows, basic filters and Watchlist/Add to cart actions. Java `/api/v1/equities/scanner/results` and `/pipeline` are backed by `EquityScannerService` and `ScannerPipelineService`; market-data contracts are in `/api/v1/market-data`. | **PARTIAL.** Current Angular does not expose the full source universe, configurable gate editor, detailed table interactions/enrichment, all async/error states, or AI shortlist workflow. Source includes public feeds, broker quotes, cached/persisted stage data and explicit AI calls; a runtime comparison remains blocked. |
| **Explore — Debts and F&O** — `src/application/dashboard.py::_render_asset_workspace` | Both subtabs currently render only “Coming soon.” No additional visible controls or data states were found in this route. F&O positions can appear as an unclassified Home holdings tab; this does not make the Explore F&O route active. | `/debts` and `/derivatives` use the shared Angular Coming Soon component. | **PARTIAL.** Source-level placeholder behavior is aligned; visual/browser parity has not been verified. Do not treat risk or trading features as the F&O screen. |
| **Explore — Mutual Funds; Home Mutual Funds tab** — `src/application/dashboard.py::_render_asset_workspace`; `src/features/home/workspace.py::_render_home_holdings_content`; `src/features/mutual_funds/validation.py` | Explore Mutual Funds currently renders “Coming soon.” On Home, broker-reported holdings render a table with Units, Avg/Latest NAV, invested/current value, P&L, return, allocation and “Not rated”; empty state advises checking the Mutual Funds tab to import a statement. Broker refresh calls `fetch_mutual_fund_holdings`; `validate_mutual_funds` validates the frame. **No active `st.file_uploader` or statement-import control was found in the routed UI.** The empty-state copy and validation module alone do not prove a CSV import workflow exists. | Angular `/mutual-funds` adds manual local holdings, editable NAV values, valuation summary/table and removal. Java `MutualFundValuationService` / `/api/v1/mutual-funds/valuation` provides valuation. | **PARTIAL.** Angular's manual-entry feature is not the Python Explore placeholder or broker-fed Home table. A Python CSV import must not be claimed until an actual UI control/callback is located. |
| **Cart** — `src/features/cart/workspace.py::render_cart_workspace`; `src/features/cart/row.py::ROW_COMPONENT`; row details use `src/features/equities/scan_table.py::render_cart_stock_details` | Empty cart message and disabled Check out; otherwise a row per item with signal, signed whole-share quantity, conditional percentage-of-holding stepper, saved-price estimate, detail, review and remove controls. Quantity must be a safe whole number; sells cannot exceed held whole shares. Totals require usable saved prices and one known currency. Check out all shows a review-only summary and explicitly places/sends no order. State is session-local: `stock_cart`, `stock_cart_review`, and `stock_cart_detail`. | Angular `/watchlists-cart` includes browser-local watchlist/cart storage, loading/error/stale states, quantity validation, estimates, remove/review and explicit no-order copy. Portfolio Thesis suggestions share `ResearchWorkspaceService`, preserve existing entries, and update the shell count. Java `/api/v1/trading/quantity-validation` validates edited quantities. | **PARTIAL.** Thesis suggestion quantities and staging are covered by mocked Angular tests. The reference compact row, percentage stepper, detail view, per-item review and exact total/error behavior have not been compared. Angular persistence is intentionally account-scoped/browser-local, not Python session state. |
| **User Settings dialog** — `src/ui/user_settings.py::render_user_settings`, `_settings_dialog`, `_render_broker_registry`, `_render_ai_provider_configurations`, `_render_ai_provider_editor` | Medium dialog with Profile, Brokers and AI providers tabs. Profile has optional name/email, country-code selector and 10-digit phone with inline validation. Brokers has callback URL and per-broker credential expanders/help/setup links. AI providers can be added, edited, selected, deleted; supports provider/model, custom model/base URL and masked key. Save surfaces load/validation/storage errors and success confirmation. Consent checkbox gates persistence of private/confidential values; no notification delivery credentials are entered here. State includes profile form keys, `registered_broker_profiles`, `settings_broker_credentials`, AI provider configs, active config id and `settings_sensitive_consent`. Services: `load_user_settings` / `save_user_settings`. | Angular `/settings` reuses its existing component as a centered modal with Profile, Brokers, and AI providers tabs; profile validation; broker-specific guidance and credential controls; AI provider CRUD; consent and save feedback. Non-sensitive preferences use account-scoped IndexedDB. Java `/api/v1/settings/profile` reuses the encrypted credential vault for consented local-mode profile persistence; broker/AI APIs continue to store secrets only in that vault. | **PARTIAL.** Settings workflow and secure profile persistence have focused regression tests. Callback editing is intentionally unavailable, custom provider entry differs, profile persistence is local-mode-only, and visual/live-provider parity remains unverified. Saved keys are not returned or browser-persisted. |
| **AI Insights and JEV** — `src/ui/header.py::render_feature_badges`; `src/features/home/workspace.py::_render_home_equity_pipeline_bar`; `src/features/equities/pipeline.py::render_equity_pipeline`; `src/features/analysis/panel.py::render_analysis_panel`; `src/features/trades/rules.py::JevRuleEngine`; `src/application/dashboard.py::_render_analysis_setup_dialog`, `_show_approved_trades` | Header popovers explain AI and deterministic JEV rules. Active actions found include Portfolio AI Thesis and Equities Stage 4 AI thesis/shortlist. JEV gates technical scanner decisions and approved trade candidates. The generic analysis panel defines scoped run, result/error/progress, rule multiselect, audit log and approved-trade UI, but repository search found no call site for `render_analysis_panel()` in the current source tree; treat that panel as defined code, not verified visible UI. The setup dialog is conditional on a queued scope. Order controls such as Instant Deploy can submit live broker orders when connected and eligible. | Angular `/dashboard` calls Java `POST /api/v1/intelligence/portfolio-thesis` for the Gemini Thesis flow using existing portfolio data. `GeminiPortfolioThesisProvider` implements the Python-compatible request/schema path; credentials are supplied for one request or resolved from the local encrypted vault. `/intelligence` remains fixture-backed; `/risk` and Java `/api/v1/risk/assess` remain deterministic. | **PARTIAL; live interaction comparison BLOCKED.** Portfolio Thesis request, normalization, credential consent, UI states, and the mocked Cart suggestion flow are implemented. Live Gemini behavior, Equities Stage 4 AI, and full JEV evaluation/audit workflow remain unverified. Never enable or exercise live trading during parity work. |
| **Risk alerts / Market Exit / Notifications** — `src/application/dashboard.py::_polling_sequence`, `_fetch_market_risk`; delivery via `src/services/ai.py` and `src/services/cloud.py` | No standalone Python Notifications screen was found. After a connected sync, held symbols can be checked against a high-water price minus configured `3 × ATR`; missing quote/error state reports no exit signal inferred. Breaches show an inline warning; configured WhatsApp/email delivery may be attempted, deduplicated per ticker/channel. “Market Exit” is a conditional live broker order button. | Angular `/notifications` has local preferences and a manual supplied-values Market Exit preview/history; delivery is disabled. `/risk` is deterministic. Java `/api/v1/notifications/configuration` and `/market-exit/evaluate` use a disabled delivery provider; no live order control is exposed. | **BLOCKED** for runtime comparison; **PARTIAL** for source mapping. Python notification sending and Market Exit are external side effects; never invoke them for parity evidence. |
| **Market Data and other routes** — Python scanner/pipeline and connected Portfolio are the only reviewed UI locations for market data. No standalone Market Data or notification-center route was found in `AppTab` / `_render_asset_workspace`. | Market freshness, source, scanner, quote, and error states appear contextually. No independent Python screen, route, or active Notifications center was found. | Angular `/market-data` displays provider/status, quote/candle data and Java job status. `/portfolio`, `/watchlists-cart`, `/notifications`, `/risk`, and `/intelligence` also have Angular routes without one-to-one Python top-level screens. Java `/api/v1/market-data/*` and `/api/v1/scheduling/jobs` back current status contracts. | **BLOCKED** for direct screen parity because the Python screen does not exist. Keep these Angular-only workspaces distinct from the GGHP reference inventory. |

### Python control-to-business-service and InvestIQ mapping

The Java column identifies existing contracts/services, not proof that the
Python feature is fully implemented in Java. Angular behavior is the current
source-level view; API-backed screens must still be verified with focused
tests and safe fixtures.

| User action / callback | Python state and business/data path | Java / Angular counterpart | Missing behavior and required regression coverage |
| --- | --- | --- | --- |
| Select a primary workspace or Explore subtab | `_render_header_tabs`; `_app_navigation_control`, `_app_explore_navigation_control`, `app_navigation`; legacy route normalization. | Angular shell navigation and `frontend/src/app/app.routes.ts`; feature routes under `frontend/src/app/features`. | Verify each parent/subtab selected state, browser back/forward, direct route, legacy normalization, cart count and responsive keyboard/touch use. |
| Connect, refresh, auto-refresh, disconnect broker | `_render_broker_connection`, `_prepare_oauth_login`, `_exchange_oauth_callback`, `_request_broker_refresh`, `_should_sync_broker_data`, `_polling_sequence`; `BrokerFactory` adapters; user settings persistence. | Java `BrokerController` and adapters; current `DisabledBrokerReadOnlyClient`; Angular `BrokersComponent` / dashboard controls dispatch safe actions. | Mock-only tests for required fields, masked values, callback state/expiry/cancel/error, disconnected/connected status, Auto interval, refresh stale-data errors and no token leakage. Live broker actions are out of scope. |
| View Portfolio metrics and holdings | `calculate_allocation` (`src/features/portfolio/metrics.py`); `render_home_dashboard` and `build_equity_holdings_display`; broker fetch methods; `equity_holdings`, `portfolio`, `mutual_funds`, `balance`. | Java `PortfolioCalculationService` and `/api/v1/portfolio/calculate`; Angular Dashboard and local Portfolio feature. | Test empty/partial holdings, rounding/sign/allocation and supported asset classes against authoritative existing financial tests; test empty/error/stale and tab states without changing calculations. |
| Select scan universe, configure gates, run/inspect scanner | `render_market_scanner`, `render_equity_pipeline`, `_stage0_prepare` and Stage handlers; `GatekeeperConfig`; `market_*` and `_equity_pipeline_state`. Data crosses public exchange feeds, broker quotes where configured, cached snapshots and provider enrichment. | Java `EquityScannerService`, `ScannerPipelineService`, `/api/v1/equities/scanner/*`; Angular `EquitiesComponent`, NgRx scanner store and `EquityScannerApiService`. | Cover each universe, empty catalog, BSE missing, each stage idle/running/failure/refresh-required/success, filter threshold boundaries, cached re-evaluation, table sort/page/filter, detail, progress/cancel, explicit AI and cart actions. Verify no external call on passive render. |
| Add/change/review/remove Cart items | `stock_cart` and `ROW_COMPONENT`; `_row_event`, `_valid_quantity`, `_estimate`, `_quote_currency`; adds originate from scanner/Portfolio suggestions. Review is display-only. | Angular `ResearchWorkspaceService`, IndexedDB store, cart component; Java trading quantity validation/rebalance calculation. | Cover safe integer and fractional/negative quantities, zero, sell-cap rounding, unavailable LTP, unknown/mixed currencies, item and all-cart review, account isolation, and assert review makes no order request. |
| Add/edit/save Profile, broker, AI settings | `user_settings.py` validation and CRUD; `load_user_settings` / `save_user_settings`; consent; `settings_*` state. | Java `UserSettingsController` / `UserProfileSettingsService` and `/api/v1/settings/profile`; Angular Settings component, account-scoped preference storage, broker and AI APIs. Sensitive profile fields and credentials are excluded from IndexedDB/NgRx. | Regression coverage checks unbounded optional Profile name, email/phone validation, provider CRUD, error/success states, session-only profile handling, encrypted-vault persistence, consent withdrawal, and stale/account-scope isolation. Callback editing and visual comparison remain gaps. |
| Run AI thesis / inspect JEV | `call_gemini_portfolio_thesis`, Stage 4 governed AI services, `JevRuleEngine`; analysis result, rule, audit and approved-trade state. Explicit actions can contact AI or place a live order. | Java `IntelligenceAnalysisService` and `RiskAssessmentService`; Angular fixture Intelligence and deterministic Risk views. | Fixture tests for no data, malformed/partial assessment, provider errors, stale result metadata, every rule boundary, decision audit and approved-but-not-executable state. No live AI or orders. |
| View/validate Mutual Funds | Broker `fetch_mutual_fund_holdings`; `validate_mutual_funds`; Home tab uses Units/NAV fields; no routed CSV upload control found. | Java `MutualFundValuationService`; Angular local `MutualFundStorageService` / valuation API. | Test required columns, finite/nonnegative values, empty states and valuation boundaries; separately establish source evidence before testing any claimed CSV import UX. |
| View Market Exit / notification state | `_polling_sequence`, `risk_high_water`, `risk_alerts`, `risk_errors`, `alerted_risk_channels`; configured Resend/Twilio senders and `BrokerInterface.place_order`. | Java `NotificationService` with disabled delivery, `NotificationController`; Angular `NotificationsComponent` manual preview/history. | Test strict `< high-water − 3×ATR` boundary and missing-data behavior with fakes; assert no notification delivery or order execution and clear per-session history/account scope. |
| Read market data or scheduler state | Scanner/pipeline cache and source freshness; provider fetches occur through explicit scanner/sync paths, not a standalone Python page. | Java `MarketDataService` / mock provider and Scheduling status; Angular Market Data page. | Test provider unavailable, stale/fresh metadata, missing quotes/candles and empty jobs. Do not claim direct GGHP screen parity. |

### Required interaction/state regression coverage

These are migration acceptance tests to add or retain in the owning Angular
feature; they were **not run** for this documentation-only inventory:

- Every surface: accessible names, keyboard and touch interaction, desktop
  and mobile layouts, loading/error/empty/stale states, and no fabricated
  success when an API or storage operation fails.
- Portfolio and broker: disconnected/configuration-required states, one
  connected state supplied only by a mock, last-good data after sync failure,
  all four Home holdings tabs, selected allocations and no accidental broker
  calls.
- Equities: every universe and conditional control; Stage 0–4 status/progress
  and eligibility; gate toggles and numeric limits; sorting/paging/filtering,
  row details, export, error/empty states, and explicit-only enrichment/AI.
- Cart: empty and populated layouts, integer quantity boundaries, sell
  holding-limit, conditional holding percentage, saved-price/currency
  handling, detail/review/remove and a network assertion that review never
  places or queues an order.
- Settings and identity: per-field validation, consent persistence boundary,
  save/load error and success feedback, account-scoped state, and no
  credentials/tokens in browser state.
- AI/JEV/notifications/market data: deterministic fixtures for warnings,
  malformed/missing provider values, rule boundaries, stale data, and
  disabled external delivery/execution. No live service is required to pass.

### Verified GGHP design-system values

Sources: `.streamlit/config.toml`, `src/ui/helpers.py::gold_theme_css`,
`brand_lockup_html`, `workspace_subtabs_css`, `broker_connect_button_css`,
`src/application/dashboard.py::_render_header_tabs`, and the custom Cart row
CSS in `src/features/cart/row.py`.

| Element | Verified source values |
| --- | --- |
| Base surface / accents | CSS overrides the configured light Streamlit base: background `#0B1220` with a top-centered radial `rgba(230,184,0,.09)` glow; gold `#C9A227`, bright gold `#E6B800`, soft gold `rgba(201,162,39,.16)`. Theme-configured light base values are `#F8FAFC` / `#F1F5F9` / `#172033`; dark theme text is `#E5EDF7`. |
| Primary panels and metrics | Bordered panel: 1.5px gold, 14px radius, dark vertical gradient, `0 16px 32px rgba(0,0,0,.28)` shadow. Metrics: 2px gold border, 3px top border, soft-gold gradient. DataFrame/Plotly: 2px gold border, 8px radius. |
| Brand and type | Shield 3.15rem square / 15px radius; desktop “GGHP” 1.8rem, weight 850, `.11em` tracking, `#F2C94C`; expansion `.88rem`/750; tagline `.78rem`; LIVE `.65rem`/750 with green indicator. At 640px: shield 2.7rem, brand 1.55rem, expansion `.8rem`, tagline `.72rem`. The app generally inherits Streamlit's configured font; LIVE explicitly uses `system-ui`. |
| Navigation | Parent segmented control uses `rgba(192,148,62,...)` borders/selected background, 14px outer radius, 48px controls, `.96rem`/600 text. Explore subtab is 44px, `.92rem`/600, 12px outer radius. The separate Home holdings tabs use `.7rem` tab radius and gold selected state. |
| Primary actions | Primary buttons use `linear-gradient(135deg,#E6B800,#B8860B)`, border `#8A6508`, dark text `#1B1400`, weight 700. Broker connect actions instead use a green `#22c55e` → `#15803d` gradient, `#16a34a` border and 12px radius. |
| Responsive / motion | Main width 1260px; top/bottom padding 4rem/2.4rem. At 900px: 1.25rem sides and horizontally scrollable tabs. At 640px: 3.5rem top, `.75rem` sides, 1.5rem bottom, columns wrap, dialogs use viewport-bounded width/height. Scanner pipeline has a 700px horizontal-scroll breakpoint; Cart rows reflow at 760px and 380px. Motion is disabled for `prefers-reduced-motion: reduce`. |

## Inventory safety and verification notes

- Python source, README and AUDIT were inspected read-only. No application was
  launched or navigated during this inventory; no Python files were changed.
- Prior source/runtime safety inspection found startup calls user-settings
  loading, conditional legacy-cloud broker cleanup, and a browser-storage
  bridge. A configured Turso deployment could therefore be read or written
  during startup. The configuration and credential values were not inspected.
  Explore actions can contact public data sources; connected broker, AI,
  notifications and order controls have external side effects. These are
  blockers to runtime/screenshot parity until an isolated safe harness exists.
- No standalone Python Market Data or Notifications route was found. No active
  Python Mutual Fund CSV upload control was found, despite a Home empty-state
  reference to importing a statement and a CSV-oriented validator.
- The screen statuses above remain **PARTIAL**, **BLOCKED**, or explicitly
  unmatched. No screen is marked PASS: source comparison is not visual,
  interaction or functional runtime evidence.

## Validation record

| Check | Result |
| --- | --- |
| Read-only Python source inspection | Completed for routed shell, Home, Cart, Equities, Settings, Analysis/JEV, broker connection, notifications/risk and relevant service code; application not launched. |
| Existing personal data, production databases, `.env`, or credential contents | Not accessed. |
| InvestIQ screenshot capture | **PASS** — initial shell captures are in `frontend/test-results/parity/` (Git-ignored). Six Portfolio state baseline captures at 1440x900 and 390x844 use a visible synthetic watermark and mocked API responses; PNG signatures and mobile document widths were checked. The expanded-row interaction was validated in Playwright but not separately captured. |
| GGHP screenshot comparison | **BLOCKED** — no reference images were available; Python was not launched because a side-effect-free runtime was not established. |
| External services, brokers, remote Turso, AI, notifications, scheduling, or trading | Not contacted or activated. |
| Java backend verification | **PASS — current change** — offline Maven `clean verify`: 172 tests, 0 failures, 0 errors, 1 skipped. Tests ran with a temporary isolated vault database and key file; the existing local vault was not read or modified. Java 21 and Spring Boot 3.5.7 remain unchanged. |
| Angular unit tests | **PASS — current change** — 29 test files, 125 tests. Includes Dashboard connected-state, last-good refresh behavior, metric missing-data behavior, Auto gating, and Thesis eligibility, as well as existing broker, Settings, and account-scope regressions. Run with `npm test -- --watch=false`. |
| Focused broker configuration/OAuth/API tests | **PASS** — 43 tests covering encrypted configuration persistence, consent, owner scope, OAuth lifecycle, and broker API responses. |
| Angular production build | **PASS WITH WARNINGS — current change** — `npm run build` generated the production bundle. Dashboard styles are 7.94 kB and Settings styles are 5.96 kB; both exceed the 4.00 kB warning threshold, while Dashboard remains below the 8.00 kB error threshold. |
| Playwright UI/security suite | **PASS — 7/7** on isolated loopback services (frontend 4300, BFF 8180 and synthetic service ports 8181–8182). Ran Portfolio broker, authentication, account isolation, and session security specs. Covers disconnected credential consent and browser-state non-persistence, mocked OAuth/status/read-only refresh and connected holdings, plus auth/session/account isolation. No existing application listener was used or stopped; no live broker or external service was contacted. |
| Source-reference validation | **PASS** — verified 19 cited Python source/document paths and 10 InvestIQ source paths exist; routed Python functions and Java controller mappings were rechecked. |
| `git diff --check` | **PASS** — no whitespace errors in tracked changes. |

## Next parity work

1. Complete screenshot and responsive comparison only after a safe, isolated
   Python runtime can be demonstrated without credentials, broker access,
   remote databases, external APIs, scheduled jobs, or order actions.
2. Resolve the supplied priority sequence after the Explore item; do not
   infer whether the next implementation target is Cart, settings, or another
   workflow.
3. Implement each screen from source evidence, with focused Angular
   regression coverage and synthetic/local test data. Preserve existing
   account-scoped IndexedDB behavior and server-managed OIDC sessions.
4. Reassess every status from evidence. Do not promote a screen to PASS based
   only on matching labels or a successful production build.
