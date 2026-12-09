# Alt-ALM — Feature → API Feasibility Matrix

**Purpose**: For every stock ALM/QC UI feature catalogued in
[`alm-ui-feature-inventory.md`](alm-ui-feature-inventory.md), determine whether Alt-ALM can implement
equivalent functionality using the documented ALM/QC REST API (or, where the project charter allows,
the OTA/COM fallback), and cite the empirical or documentary evidence for that verdict.

**Date**: 2026-08-12
**Server**: ALM 26.1 sandbox (internal `SiteVersion 20.0 (Build 20.00.0.143)`), API-key auth, Customer
Admin SA role.
**Method**: UI inventory (row list) × [`alm-api-reference.md`](alm-api-reference.md) ×
[`alm-data-model.md`](alm-data-model.md) × [`live-probe-log.md`](live-probe-log.md). **Wherever
sources conflict, `live-probe-log.md` wins** — it is the only document built entirely from direct
observation against our target server.

**Numbering note**: the source UI inventory does not number its feature rows individually (only a
module-level count-summary table). This document assigns its own sequential `#` across every markdown
table row in the inventory, plus every `Views:` bullet (treated as a feature). That yields **218**
numbered rows here versus the inventory's self-reported "231" grand total — the ~13-row gap is
entirely descriptive tab-name lists (e.g. "BPT tabs: Details, Manual Implementation, …", "Test Plan
tabs: …") that the inventory's own count-summary appears to have expanded into per-tab counts but which
were never present as distinct table rows to carry forward here. **No table row or Views bullet from
the source document was skipped.**

## Verdict legend

| Verdict | Meaning |
|---|---|
| `FULL` | Achievable with documented REST, probe-verified or unambiguous docs |
| `FULL*` | Achievable via REST, but by an indirect/non-obvious route — footnote required |
| `PARTIAL` | Core works, identified gaps (stated in Notes) |
| `OTA` | REST-impossible, OTA/COM fallback candidate — **see callout below: reachable and writable on this deployment via the OTA sidecar [probe8]** |
| `NO` | Not achievable via any allowed API (documented REST or OTA) — honest gap |
| `N/A` | Desktop-client concept that doesn't map to Alt-ALM, or a documentation/architectural note rather than a buildable feature |
| `UNVERIFIED` | Plausible per docs but not probed; the confirming experiment is named |

> **⚠️ UPDATE 2026-08-13 — OTA fallback confirmed REACHABLE and WRITABLE on this deployment [probe8]**
>
> Probe 7's "OTA is unreachable on this SaaS instance" conclusion is **superseded**. The failure was
> caused by a hand-extracted 4-DLL OTA client payload, not by the server. Using ALM's own properly
> deployed client (`%LOCALAPPDATA%\HP\ALM-Client\<version>\OTAClient.dll`), `InitConnectionWithApiKeyEx`
> connects and authenticates cleanly (`Connected/LoggedIn/ProjectConnected` all True) — the SaaS SSO
> front door is **not** an obstacle when the correct client is used [probe8]. Writes are verified: a
> test folder and a test were created and deleted via OTA, and a **business component was created and
> deleted** — BPT is reachable and writable via OTA (see BPT rows below) [probe8].
>
> **Practical effect: the 23 rows marked `OTA` below are implementable via the OTA sidecar**, subject
> to real environment constraints: the sidecar must run as a **32-bit Windows host process**, using a
> **version-matched client copied from ALM's own deployed install** (not an installer-extracted
> payload), with **per-user COM registration written from a 32-bit process** and **separate type-library
> registration** (`RegisterTypeLibForUser`) — omitting any of these reproduces the old
> `TYPE_E_ELEMENTNOTFOUND`/"Invalid server response" failures [probe8]. This is still a real,
> non-trivial sidecar to build (ADR 0003) — it is not a REST substitute, and REST itself still cannot
> reach any of these features.
>
> ⚠️ **This "23" is superseded below — see the 2026-08-13 update.** The OTA-reachable row count grew
> to 29 the same day (Probes 11–12).

> **⚠️ UPDATE 2026-08-13 — Probes 11–12 re-check all 21 `NO` verdicts; 6 flip to `OTA`, 1 to `FULL*`,
> 1 to `UNVERIFIED`**
>
> Driven by a web-research pass (`_raw/no-verdict-recheck.md`), Probe 11 (REST, read-only) and Probe 12
> (OTA, read-only) re-checked every row this document had scored `NO`. **Six rows move `NO` → `OTA`**:
> #129 Business View Graphs, #132/#133 Report authoring (template surface only — authoring new raw SQL
> stays out of scope), #145 Scorecard/KPI, #166 Alerts row indicators (now aligned with siblings
> #109/#196/#197, previously scored independently and inconsistently), and #205 Data-hiding per group
> per module. **One row moves `NO` → `FULL*`**: #18 Analyze/Analyze and Apply to Children — the Testing
> Policy matrix turned out to be a documented lookup table (not a hidden algorithm), fully readable via
> `TDConnection.Customization.RBT`; Alt-ALM captures it once per project (OTA) and computes Testing
> Level/Time client-side over the already-REST-writable `rbt-*` fields, same pattern as #13/#14. **One
> row moves `NO` → `UNVERIFIED`**: #186 Per-attachment History (the sandbox has no attachment to test
> against — genuinely unresolved, not confirmed absent). **Thirteen rows are CONFIRMED NO** on
> stronger evidence than before (docs research, plus — for #209/#210 — direct OTA evidence rather than
> inference): #20, #51, #52, #83, #107, #119, #130, #134, #170, #175, #209, #210, #214.
>
> ⚠️ **Probe 12 was READ-ONLY — do not read "OTA" as "write-verified" for any of the six newly-flipped
> rows.** It confirmed the underlying COM sub-objects exist and are *readable* (KPI types, report
> templates, business views, alert lists, module/permission objects) and that the documented
> Add/Remove/Delete methods are *present*; it did not attempt a single write against any of them. Write
> capability on all six is `UNVERIFIED` ("write test not yet run"), same caution already standing for
> several of the original probe8 OTA rows. See `live-probe-log.md` Probe 11/Probe 12 for the full
> per-row detail and `_raw/no-verdict-recheck.md` for the web-research trail that drove the re-check.

Evidence citation shorthand: `[probeN]` = `live-probe-log.md` Probe *N*; `[api-ref §x]` =
`alm-api-reference.md` section *x*; `[data-model §x]` = `alm-data-model.md` section *x*;
`[no-verdict-recheck]` = `_raw/no-verdict-recheck.md` (web-research pass over the `NO` verdicts,
2026-08-13, driving Probes 11–12).

---

## 1. Requirements Module

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 1 | New Requirement / New Folder | FULL | `POST requirements` | [probe4] 201; [api-ref §6.1] | Folder = `type-id=1`, same create call |
| 2 | Delete Requirement/Folder | FULL | `DELETE requirements/{id}` | [probe4][probe5][probe6] cleanup, all DELETEs 200 | Bulk `?ids-to-delete=` also available |
| 3 | Rename Requirement | FULL | `PUT requirements/{id}` | [probe4] rich-text PUT 200 on requirement demonstrates the PUT mechanism | Same call, `name` field |
| 4 | Cut/Copy/Paste Requirement | PARTIAL | `POST requirements/copy`; `PUT parent-id` | [api-ref §5] generic `copy` sub-resource exists, gated `SupportsCopying`, never write-probed | Cut/paste via reparent+recreate is FULL by ordinary CRUD |
| 5 | Move (drag / Move Up/Down) | PARTIAL | `PUT parent-id` | Reparent **verified, probe 72** (tests, test folders, requirements, test sets, test-set folders; subtree follows; a cycle is a 500 that commits nothing) — built as "Move to…" | Sibling reorder (Move Up/Down) field/mechanism unconfirmed |
| 6 | Convert to Tests wizard | FULL* [^composite] | `POST tests` + `POST requirement-coverages` | [api-ref §6.1/§6.2] both sub-steps 201-verified | Composite client-side operation, no single endpoint |
| 7 | Assign to Release/Cycle | UNVERIFIED | `PUT target-rel/target-rcyc` OR `POST requirement-target-releases` | [data-model §2.10/§7] two candidate write paths, neither probed | Exp: try both, compare |
| 8 | Find / Go to Requirement by ID | FULL | `GET requirements/{id}` | Used as the verification step in every probe round | |
| 9 | Expand/Collapse All | FULL | none — client-side | N/A | Pure Alt-ALM tree-state, no server call needed |
| 10 | Renumber | UNVERIFIED | unknown | No field/mechanism identified anywhere | Exp: attempt PUT on an order-like field, observe |
| 11 | Change Requirement Type | UNVERIFIED | `PUT type-id` | `type-id` is `Reference`, not flagged read-only, but post-create editability untested | Exp: PUT type-id on existing requirement, check 200 + field-set change |
| 12 | Add Requirement Traceability (Tree/By-ID From/To) | FULL | `POST req-traces` | [api-ref §6.3][data-model §2.4] 201 verified | `from-req-id`/`to-req-id` |
| 13 | Impact Analysis (Traceability tab) | FULL* [^clientside] | `GET req-traces` | Client-side graph walk over verified reads | No server endpoint computes the cascade |
| 14 | Configure Traceability Matrix | FULL* [^clientside] | `GET req-traces` + `GET requirement-coverages` | Underlying link data is fully REST-readable | 4-stage wizard is stock-UI-only; Alt-ALM builds its own equivalent view |
| 15 | Add to Coverage (Without/Include Children) | FULL* [^composite] | `POST requirement-coverages` (looped) | [api-ref §6.2] 201 verified for one link | "Include children" = client-side recursive loop |
| 16 | Coverage by Test Configuration | PARTIAL | `GET test-config-coverages` | [data-model §2.3] auto-create side effect confirmed; full CRUD unverified | View works; direct create/manage unconfirmed |
| 17 | Risk Assessment questions | PARTIAL | `PUT rbt-*` fields — **custom values write and ALM recomputes risk server-side (probe 48)**; questionnaire answers stay OTA-only | 27 `rbt-*` fields exist, LookupList-bound [api-ref §8]; generic requirement PUT mechanism verified, this specific field-write not individually probed | |
| 18 | Analyze / Analyze and Apply to Children | FULL* [^clientside] | `PUT rbt-*` (REST, existing, see #17/#19) + one-time OTA read of `Customization.RBT` | [probe12 §12.1] `TestingPolicyMatrix`, `RiskCalculationMatrix`, `TestingLevelPercentage`, `TestingEffortForFCLevel` all read successfully; `rbt-*` fields already REST-writable [api-ref §8] | **UPDATED 2026-08-13 (Probe 12), retracts prior `NO`**: ~~No computation endpoint in resource-list/Swagger; scoring algorithm undocumented~~ — Analyze is a documented lookup table, not a hidden algorithm [no-verdict-recheck], and the table itself is OTA-readable. Alt-ALM reads the matrix once per project (admin config, changes rarely) via OTA, then computes Testing Level/Time client-side, same pattern as #13/#14. **Never hardcode the matrix values** — they are per-project admin config; the sandbox's own `TestingPolicyMatrix` happens to be risk-only (ignores functional complexity) while `RiskCalculationMatrix` genuinely combines both axes. Accessors are parameterized properties (2 indices for the matrices, 1 for the per-level arrays) — a "wrong number of parameters" error means wrong arity, not unsupported |
| 19 | Override Testing Level/Time | FULL | `PUT rbt-use-custom-tl-and-te` + custom level/hours | Probe 48: stored; hours are whole numbers (Integer) | |
| 20 | Risk export to Word | NO | none | Desktop-local Word-COM automation — **reconfirmed** [no-verdict-recheck]: official docs state Word must be installed locally to generate the report; neither REST nor OTA has anything to reach here | Alt-ALM can build its own export instead; same category as #189/#193 |
| 21 | Business Models Linkage | UNVERIFIED | `bpm-folders` + linkage fields; OTA `BPMLinkFactory` | Collection exists [data-model §1]. **Probe 67**: models, elements and paths are OTA-only (`BPModelFactory`; REST has folders and `bpm-link` alone) and are READ in Alt-ALM's Business Models panel (PR #61, diagram drawn from ALM's geometry); a path's / element's represented requirement is `REP_REQ_ID`. Linkage writes never probed | Exp: write-probe a `bpm-link` on a project with models |
| 22 | Version comparison | FULL* [^clientside] | `GET requirements/{id}/versions` | Sub-resource exists [api-ref §5] | Comparison is a client-side diff of two fetched versions, not a server endpoint |
| 23 | Baseline capture/compare | OTA | none | Confirmed absent from REST — zero resource-list hits [probe3] | OTA fallback candidate |
| 24 | Import from Word/Excel | PARTIAL | `POST requirements` (bulk, after Alt-ALM parses the file itself) | File parsing is Alt-ALM's own client-side logic, outside ALM's API surface | Record creation via bulk POST is FULL once parsed |
| 25 | Attachments | FULL | `POST/GET/PUT/DELETE .../requirements/{id}/attachments` | [data-model §6] both octet-stream+Slug and multipart ref-subtype=1 confirmed working | |
| 26 | Rich text Description/Comments | PARTIAL | `PUT description`/`req-rich-content` | [api-ref §7][probe4] VERIFIED storage+sanitizer | Not byte-identical round-trip; compare canonicalized HTML |
| 27 | *(View)* Requirements Tree | FULL* [^clientside] | `GET requirements` + walk `parent-id` | "Subject"-style breadcrumb path isn't returned by REST; rebuild client-side | |
| 28 | *(View)* Requirements Grid | FULL | `GET requirements?query=…` | Standard query grammar [api-ref §4] | |
| 29 | *(View)* Coverage Analysis | PARTIAL | `GET requirement-coverages`/`test-config-coverages` | Underlying data REST-readable; stock page itself 404'd in docs research | Client-side reconstruction |
| 30 | *(View)* Traceability Matrix | FULL* [^clientside] | Same as #14 | | |
| 31 | *(View)* Web Client Requirements tab | FULL | Same as #27/#28 | Native web-client parity confirms REST support exists | |

[^composite]: "Composite" = Alt-ALM issues multiple ordinary, individually-verified REST calls in sequence/loop; no single ALM server endpoint performs the whole operation.
[^clientside]: "Client-side" = Alt-ALM computes/renders the view itself from REST-readable data; the stock desktop feature's computation/wizard has no server equivalent to call.

---

## 2. Test Plan + BPT + Test Resources Module

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 32 | New Folder / New Subject | FULL | `POST test-folders` | [data-model §3] 201 verified | Root = id 2 "Subject", project-specific, discover at runtime |
| 33 | New Test | FULL | `POST tests` | [api-ref §6.4] 201 verified | |
| 34 | Copy/Cut/Paste (same project) | PARTIAL | `POST tests/copy` | Generic `copy` endpoint exists [api-ref §5], never write-probed | Cut/paste via ordinary CRUD is FULL |
| 35 | Copy/Paste cross-project | FULL* [^crossproj] | `GET`/`POST` against two project sessions | Every underlying entity type individually CRUD-verified | Bypasses the desktop UI's same-session/same-version constraint entirely |
| 36 | Delete / Rename (test/folder) | FULL | `DELETE`/`PUT` | Confirmed via create+cleanup delete cycles every probe round | |
| 37 | Find / Go to Test | FULL | `GET tests/{id}` | | |
| 38 | Sort / Filter | FULL | Query grammar (`order-by`, `query{}`) | [api-ref §4] | |
| 39 | New Design Step | FULL | `POST design-steps` | [api-ref §6.4][probe4] 201, **contradicts stale doc's "not applicable"** | |
| 40 | Call to Test | UNVERIFIED | `PUT design-steps.link-test` | `link-test` field IS present on the design-step create response [api-ref §6.4], never independently write-probed | Exp: PUT link-test to a test id, verify readback + stock-UI rendering |
| 41 | Generate Script | N/A | none | Desktop-local automation-framework skeleton generation | Not applicable to Alt-ALM's manual/API-driven test model |
| 42 | Convert manual test → component | OTA | none | Depends on Business Components, REST-blocked [probe6] | BPT verified writable via OTA — component create/delete confirmed [probe8] |
| 43 | New Test Configuration | UNVERIFIED | `POST test-configs` | Existence + relationship confirmed via side effect [data-model §2.6]; **direct create never write-probed** | Exp: POST test-configs with name+parent-id against a known test |
| 44 | Map Parameters | UNVERIFIED | `test-configs.data-obj` (XML) | Field exists, structure never probed | Exp: build a config via stock UI, GET it, inspect `data-obj` |
| 45 | New Parameter / Insert Parameter (`<<<name>>>`) | FULL | `POST tests/{testId}/test-parameters` (define); `POST design-steps` entity-encoded token (alt. define, `has-params=Y`); `POST step-parameters` (value) | [data-model §6][api-ref §6.4][probe9] both entities and both creation routes VERIFIED 201; `PUT test-parameters/{id} default-value` VERIFIED 200 | **RETRACTED 2026-08-13**: previously PARTIAL because `step-parameters` (the value-recording side) was believed to have **NO REST creation path**. Probe 9 found the missed `test-parameters` collection plus a `parent-id` shape bug — see Generator appendix |
| 46 | Link to Model / Add to Linkage (BPM) | UNVERIFIED | `bpm-folders` + linkage fields | Same as Requirements #21 | |
| 47 | Baseline / Audit Log / Check-in-out / Compare versions (test) | PARTIAL | `.../tests/{id}/versions` | Full VC confirmed present via `vc-*` field set [data-model §5]; Audit Log confirmed **partial-only** (status changes visible only) | Baseline = NO (absent) |
| 48 | Resource tree (typed folders) | UNVERIFIED | `resources`/`resource-folders` | Collections exist, direct create never write-probed [data-model §3/§7] | Exp: direct create probe |
| 49 | Upload File/Folder (Resources) | UNVERIFIED | attachment-style upload against a resource | Resource file-CONTENT historically staff-disclaimed REST-unsupported (2017); not re-checked on 24.1+ | Exp: attempt upload against a resource entity |
| 50 | Download (Resources) | UNVERIFIED | symmetric to #49 | | |
| 51 | Application Area Viewer | NO | none | No REST surface for structured Application Area content beyond generic resource CRUD | |
| 52 | Dependencies (Used by/Using) | NO | none | No relationship-tracking endpoint found for resources | |
| 53 | History (Resources) | UNVERIFIED | `GET resources/{id}/audits` | Sub-resource exists per generic contract (24-collection list, [api-ref §5]), never individually probed | Same partial-coverage caveat as requirement audits applies if confirmed |
| 54 | Business Components tree | OTA | none | `GET /components` → **403 operation-forbidden**; `GET /business-components` → **404** [probe6] | REST-blocked, but **verified reachable and writable via OTA** — `ComponentFactory` reads (4 folders visible) and a component was created and deleted (folder → subfolder → `ComponentFactory.AddItem`) [probe8]. The REST 403 was structural (owner/subfolder requirements), not a licence gate |
| 55 | BPT composition (flows) | OTA | none | Depends on #54 | Same OTA path as #54 — reachable via `ComponentFactory` [probe8] |
| 56 | Add/Delete manual step (Component) | OTA | none | Depends on #54 | Same OTA path as #54 [probe8] |
| 57 | Keep Editable / Sync to Automation | OTA | none | Depends on #54 | Same OTA path as #54 [probe8]; this specific sub-operation itself not individually probed |
| 58 | *(View)* Test Plan Tree | FULL* [^clientside] | `GET test-folders`+`tests`, walk `parent-id` | | |
| 59 | *(View)* Test Plan Grid | FULL | `GET tests?query=…` | | |

[^crossproj]: The desktop client's "same version/patch" constraint is a **UI/session** limitation, not an API one — a BFF holding two authenticated project sessions can read every field/attachment of a source test and recreate it via ordinary verified CRUD calls in a different project, with no version/patch coupling. This is a genuinely surprising capability gain over the stock client.

---

## 3. Test Lab Module

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 60 | Create test set folder / set | FULL | `POST test-set-folders` / `POST test-sets` | [data-model §2.7] 201 verified both | Root = id 0 "Root" |
| 61 | Assign set to release/cycle | UNVERIFIED | unknown field | No release/cycle reference field confirmed on test-set | Exp: fetch test-set field metadata, locate + write-probe the field |
| 62 | Copy/Cut/Paste set or folder | PARTIAL | `POST test-sets/copy` | Generic `copy` endpoint exists, never write-probed | |
| 63 | Pin test set to baseline | OTA | none | Depends on Baselines, confirmed absent from REST | |
| 64 | Clear pinned baseline | OTA | none | Same dependency | |
| 65 | Reset test set | UNVERIFIED | unknown | Page never reviewed, no evidence either way | Exp: capture stock-UI traffic |
| 66 | Purge Runs | OTA | none | Confirmed absent as a REST endpoint; only per-id `DELETE runs/{id}` exists | Manual per-run delete IS a working REST substitute already |
| 67 | Mail / Export test set | UNVERIFIED | `POST .../{id}/mail` | Endpoint exists (19 types) but **4/4 attempted body shapes failed** [probe5/probe6][data-model §7] | Exp: capture stock web client's mail POST body |
| 68 | Select Tests (add instances) | FULL | `POST test-instances` | [data-model §2.7] 201 verified | |
| 69 | Go to Test by ID (Web Test Lab) | FULL | `GET tests/{id}` | | |
| 70 | Test Instance Details (full dialog) | PARTIAL | `GET test-instances/{id}` + sub-reads | 32 fields confirmed [probe2]; Runs/Attachments/Linked Defects composable; History = audits-partial | |
| 71 | Host Manager | UNVERIFIED | `bv-hosts`/`host-groups` | Full CRUD present per resource-list [probe3], **zero write-probes** [data-model §7] | Exp: direct CRUD probe |
| 72 | Run with Manual Runner | FULL* [^fastrun] | `PUT test-instances/{id}` (status) | [data-model §2.9][probe6] Fast_Run synthesis reliable 3/3 | Direct `POST runs` FAILS definitively |
| 73 | Run with Sprinter | N/A | none | Desktop-only third-party tool integration | Not applicable — Alt-ALM is its own runner |
| 74 | Continue Manual Run | PARTIAL | `PUT run-steps/{id}` (incrementally) | Run-step PUT confirmed [probe6]; "resume"/locking semantics unprobed | |
| 75 | Run with Automatic Runner | OTA | `POST test-executions` | Confirmed to DISPATCH [probe5] but fails with "no agent configured" — requires provisioned Lab hosts | Out of practical REST-only reach without lab infrastructure |
| 76 | Execution Flow conditions (arrows) | UNVERIFIED | opaque test-set description blob | Readable via GET, structure undocumented | Exp: configure a flow in stock UI, GET the field, reverse-engineer format |
| 77 | Automation tab (On-Failure/Notification rules) | UNVERIFIED | unknown | No REST surface identified anywhere (resource-list, Swagger) | Same experiment as #76 |
| 78 | On Test Failure per-test override | UNVERIFIED | unknown | Same reasoning as #77 | |
| 79 | *(View)* Execution Grid | FULL | `GET test-instances?query=…` | | |
| 80 | *(View)* Execution Flow diagram | UNVERIFIED | Same as #76 | | |
| 81 | *(View)* Timeslots sub-area | OTA | none | Confirmed absent from REST [probe3] | OTA `Host`/`HostTimeOut` fallback candidate |
| 82 | *(View)* Last Run Report pane | PARTIAL | `GET runs/{id}` + attachments | Tool-specific binary report formats (Sprinter/UFT) readable as blobs; interpretation out of scope | |
| 83 | *(View)* Live Analysis tab | NO | none | Never server-persisted, ALM Enterprise-only per inventory — **reconfirmed** [no-verdict-recheck]: docs describe dynamic on-the-fly charts by design, no REST/OTA persistence surface found anywhere | Alt-ALM's own dashboard layer (#125/#127/#128, `FULL*`) is the substitute, no OTA fallback needed |
| 84 | *(View)* Web Client Test Lab equivalent | FULL | Same underlying REST as desktop | | |

[^fastrun]: `POST runs` fails on this server with a reproducible, bimodal error (`"Fail to get a must number attribute 'TESTSET'"` or `"Failed to post step"` depending on field set — 8 attempts across 2 rounds, [data-model §2.9]). The only confirmed path is `PUT test-instances/{id}.status`, which makes the server synthesize a full `run` entity named `Fast_Run_<M>-<D>_<HH-MM-SS>` with auto-copied `run-steps` — verified reliably 3/3 sessions [probe6].

---

## 4. Test Runs Module

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 85 | View Test Runs (filter/sort + Details/Report/Results/History/Event Log) | PARTIAL | `GET runs?query=…` + `GET runs/{id}` | List/filter FULL; Details/Report FULL; History = audits-partial; Event Log endpoint unidentified | |
| 86 | Link defect to run/step (indirect links) | PARTIAL | `POST defect-links` | [api-ref §6.5] verified for `defect`/`requirement` second-endpoint-types only | `run`/`instance`/`set`/`test` as target types UNVERIFIED |
| 87 | Create a run | FULL* [^fastrun] | `PUT test-instances/{id}` → Fast_Run | [data-model §2.9][probe6] | Direct `POST runs` fails definitively, 8 attempts |
| 88 | Create run step | FULL* [^fastrun] | Auto-copy on Fast_Run synthesis | [probe6] count matches design-step count exactly (2↔2, 1↔1) | Independent standalone `POST run-steps` never probed |
| 89 | Read/update/delete run step | FULL | `GET/PUT/DELETE run-steps/{id}` | [probe6] status-flip to Failed confirmed working | |
| 90 | Continue Manual Run | PARTIAL | See #74 | | Cross-referenced with Test Lab |
| 91 | Run Details page (OS info, Attach to Run, New Defect, Start/End/Cancel) | PARTIAL | `PUT run` fields + attachments + defect create/link | Attach-to-Run FULL (generic contract); New-Defect-auto-link = client orchestration of two verified calls | OS-info field writability on a Fast_Run-synthesized run unconfirmed |
| 92 | Step Details page (Pass/Fail Selected, Attach to Step, New Defect) | FULL* [^composite] | `PUT run-steps` status + attachments + defect create/link | All 3 sub-calls individually verified | Multi-call client orchestration |
| 93 | Web Client Manual Runner (custom statuses, arrow-key nav, in-run defect linking) | PARTIAL | `PUT runs/status` | Fixed status list is LookupList-bound; whether arbitrary custom statuses are accepted is unconfirmed | Exp: PUT a custom-defined status string, verify — arrow-key nav + P/F/B/N result keys built 2026-12-09 (Alt-ALM's own binding; ALM's exact keys UNVERIFIED) |
| 94 | *(Views)* Test Runs / Test Set Runs / BVS Runs tabs | FULL | `GET runs?query=…` scoped by test-set/subtype | BVS is ALM-Edition-specific — license-tier UNVERIFIED on this instance | |
| 95 | *(View)* Web Client Test Runs tabs | PARTIAL | Same composition as #85 | | |

---

## 5. Defects Module

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 96 | New Defect | FULL | `POST defects` | [api-ref §6.5] 201 verified | |
| 97 | Go to Defect | FULL | `GET defects/{id}` | | |
| 98 | Send by E-mail / Send IM | N/A | none | Alt-ALM sends its own mail rather than using ALM's | See #198 |
| 99 | Defect Details (4-tab dialog) | FULL | `GET/PUT defects/{id}` + attachments + defect-links + audits | | |
| 100 | Export (grid: text/Excel/Word/HTML) | FULL* [^composite] | Alt-ALM's own client-side export from already-fetched grid data | No ALM export endpoint needed; Project Reports read path also FULL for pre-built reports | |
| 101 | Copy / Paste (within/across projects) | FULL* [^crossproj] | Ordinary defect CRUD across two sessions | Same reasoning as Test Plan #35 | |
| 102 | Copy URL / Paste URL | FULL | none — Alt-ALM's own routing | Trivial, no ALM API involved | |
| 103 | Delete | FULL | `DELETE defects/{id}` | | |
| 104 | Select All / Invert Selection | FULL | none — client-side | | |
| 105 | Find / Find Next / Replace | FULL | client-side search + `PUT` for replace | | |
| 106 | Update Selected (bulk) | PARTIAL | `PUT .../defects;type=collection` | [api-ref §4.5] mechanism fully documented and structurally consistent with the verified single-write path (deterministic field order applies); **bulk endpoint itself not independently write-probed this session** | Downgraded from the UI inventory's FULL — stricter evidence bar applied here |
| 107 | Text Search | NO | none | Server FTS index, opt-in, confirmed absent from REST — **reconfirmed** [no-verdict-recheck]: enabling it is a DB-schema-level SQL full-text-index operation, not an application feature; a guessed REST doc path 404'd | |
| 108 | Find Similar Defects / Similar Text | OTA | OTA sidecar: `Bug.FindSimilarBugs` / `BugFactory.FindSimilarBugs` | OTA-only per doc [api-ref §6.5]; **BUILT 2026-12-03** (probe 59): Similar Defects tab, sidecar-backed | |
| 109 | Alerts / Clear Alerts | OTA | `TDConnection.AlertManager` | Confirmed absent from REST [probe3]; read-reachable via OTA — `AlertList(<filter>)` works (0 in this sandbox), `GetFilterText()`, `DeleteAlert`, `DeleteAlertsByFilter`, `CleanAllAlerts` all present [probe12 §12.2] | Write/delete capability UNVERIFIED — read-only probe |
| 110 | Flag for Follow Up | OTA | none | No dedicated source located | |
| 111 | Pin / Unpin | UNVERIFIED | unknown | No REST surface identified distinct from Favorites | Exp: capture stock-UI traffic on pin action |
| 112 | Set / Clear Default Values | N/A | none | Pure client-side create-form convenience, no server concept | |
| 113 | Grid Filters / Filter-Sort / Group By | PARTIAL | Query grammar FULL for filter/sort | `groups/{field}` alm-web-dialect endpoint exists, body shape UNVERIFIED [api-ref §3.5] | Grouping is client-side aggregation |
| 114 | Indicator Columns | FULL | client-side rendering | | |
| 115 | Information Panel (docked History/Linked Entities preview) | PARTIAL | `GET defect-links` (FULL); History = audits-partial | Inline-edit-in-panel UNVERIFIED | |
| 116 | Select Columns / Refresh All | FULL | client-side | | |
| 117 | Favorites | PARTIAL | `GET/POST favorites` | Confirmed [wave-1, cited in inventory] | Full CRUD/permissions UNVERIFIED |
| 118 | Project Reports / Graphs from module | PARTIAL | `GET reports/{id}?alt={mime}` | FULL for existing shared reports | Create/design = NO (UI-only Report Wizard) |
| 119 | Global Search | NO | none | No dedicated cross-project search endpoint identified — **reconfirmed** [no-verdict-recheck]: "ALM Global Search" is a separately-branded legacy Windows/Linux add-in (versioned 12.53–15.51), not a built-in REST/OTA capability; no evidence it survived into 24.1+ | Bundled with Text Search FTS absence |
| 120 | Share Analysis Item | FULL | `GET reports/{id}?authKey=…` | Read path exists once shared once in the stock UI | |
| 121 | Drill-down on graph segment | FULL* [^clientside] | Filtered `GET` against the underlying entity collection | Stock UI computes this client-side from graph data; Alt-ALM implements the equivalent directly against raw entities | |
| 122 | Linked Entities tab | FULL | `POST/GET defect-links` | [probe4] 201 for `defect`/`requirement` second-endpoint-types | |
| 123 | History tab | PARTIAL | `GET defects/{id}/audits` | Exists on 24 entity types [probe3], **coverage confirmed incomplete** — status-field changes only; creates/memo PUTs invisible [probe4 §10] | |

---

## 6. Dashboard / Analysis Module

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 124 | Analysis View tree (read existing) | FULL | `GET analysis-item-folders`, `GET analysis-items` | **Probe 61 (2026-12-03)**: whole tree over REST - 22 folders, 79 items; a graph's axes are in `filter-data` XML. BUILT: Analysis View panel (tree + item detail). Summary graphs DRAWN from their own definition (PR #51); filtered (PR #52) and related-axis (PR #54) too. **Age graphs DRAWN by ALM over OTA** (probe 66, PR #58: `BugFactory.BuildAgeGraph` via the sidecar). **Progress and Trend graphs DRAWN by ALM over OTA** (`GraphBuilder`, PR #59) for defects, requirements, tests and test instances. Summed graphs, component graphs and unread periods/resolutions refused with the reason | Create/design NO across all types |
| 125 | Dashboard View (pages, compose) | FULL* [^clientside] | `GET dashboard-folders`, `GET dashboard-pages`, `GET dashboard-pages/{id}/items` | **Probe 65 (2026-12-03)**: a page's cells (analysis item + row/column/width/height) read over REST - probe 62's "not on REST" had tried only `dashboard-page-items`. BUILT: Dashboard View panel, cells drawn as the Analysis View draws them | Compose/edit not built (POST/PUT advertised by the entity list, untried) |
| 126 | Entity Graphs (read existing) | UNVERIFIED | `graphs/{ID}/layouts/{name}` | Tech-Preview endpoint 404'd this round | Exp: re-check live Swagger; try `reports/{id}?alt=mime` against an Entity-Graph item |
| 127 | Create/configure new Entity Graph | FULL* [^clientside] | Client-side rendering from raw entity queries | | |
| 128 | Composite Graphs | FULL* [^clientside] | Client-side composition of multiple entity queries | | |
| 129 | Business View Graphs | OTA | `Customization.BusinessViews`, `GraphBuilder` | [probe12 §12.2] 37 views enumerable (Components, Defects, Defects_Assigned_to_me, …); `GraphBuilder` exposes `BuildGraph`, `BuildMultipleGraphs`, `CreateGraphDefinition`, `GetGraphResultFromString` | **UPDATED 2026-08-13 (Probe 12)**: ~~Business Views metadata out-of-scope family, no REST surface confirmed~~ retracted for OTA — REST itself stays `NO` (uncontested). Graph-build/render capability confirmed read-reachable only; UNVERIFIED for write/generate |
| 130 | PPT Graphs (Releases module) | NO | none | Depends on KPIs/scope items, confirmed largely absent from REST | **Not re-probed** — the web-research pass flagged this as sharing #145's `KPIFactory`/`ScopeItemFactory` dependency, but Probe 12's actual read pass only exercised the Scorecard/KPI-types path (#145); verdict left as `NO` here pending a dedicated check |
| 131 | Project Reports (read existing) | FULL | `GET reports/{ID}?alt={mime}` | Documented, consistently cited read path | Only for items already created+shared in UI |
| 132 | Create/design new Project Report | OTA | `Customization.ReportProjectTemplates` | [probe12 §12.2] 79 templates enumerable, with Add/Get/Remove | **UPDATED 2026-08-13 (Probe 12)**: ~~UI-only Report Wizard~~ retracted for the *template* surface — reachable read-only via OTA. Authoring an entirely new report architecture from nothing is still `NO` — no OTA/REST path builds one. The forum-sourced `OtaReport80.Reporter`/`ReportConfig` render pipeline is `UNVERIFIED` — **not registered on this deployment** (`REGDB_E_CLASSNOTREG` on all three candidate ProgIDs) [probe12 §12.4], and not needed since templates are reachable directly via `Customization` |
| 133 | Excel Reports (standard SQL) | OTA | `Customization.ReportProjectTemplates` | [probe12 §12.2] Same template surface as #132 | **UPDATED 2026-08-13 (Probe 12)**: template surface reachable read-only via OTA. Authoring *new* raw-SQL reports through Alt-ALM **remains out of scope by hard constraint** (`CLAUDE.md`) — now a "we choose not to," not "we structurally cannot," reason, but the constraint stands; not a gap to close |
| 134 | Live Analysis Graphs | NO | none | Never server-persisted, no REST surface — **reconfirmed** [no-verdict-recheck], same evidence as #83 | |
| 135 | Web Client Dashboard (25.1+ native) | PARTIAL | Same graph-read caveats as #124 | Create/edit NO via documented REST | |
| 136 | 26.1 Tech-Preview "Web Graphs" | PARTIAL | Export-as-image confirmed existing in Tech Preview per inventory | Broader API surface UNVERIFIED | Exp: probe the Tech-Preview export endpoint directly |
| 137 | Drill-down on graph segment (Dashboard) | FULL* [^clientside] | Same as #121 | | |
| 138 | Add graph to Dashboard page | FULL* [^clientside] | Client-side compose | | |
| 139 | Export graph as image | PARTIAL | Web 26.1 TP confirmed | Desktop export mechanism UNVERIFIED | |

---

## 7. Releases / Libraries / Management Module

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 140 | Releases (tree + Details/Status/Master Plan/Release Scope/Scorecard) | PARTIAL | `POST/GET/PUT/DELETE releases` | Core CRUD FULL [api-ref §6.7] 201 verified | Master Plan/Release Scope/Scorecard = see #144/#143/#145 |
| 141 | Cycles | FULL | `POST release-cycles` | [data-model §6][probe5] 201 verified; dates validated inside parent release's window | |
| 142 | Milestones/KPIs (PPT) | PARTIAL | `POST milestones` | Core CRUD FULL [data-model §2.8] 201 verified, `parent-id=MS_RELEASE_ID` | KPI computation/thresholds = NO, no REST surface identified |
| 143 | Release Scope items | UNVERIFIED | unknown | Linkage mechanism (req/test/test-set/defect → release) not identified; milestone response's `milestone-scopeitem-count` hints at a sub-structure | Exp: full field dump of milestone metadata; probe scope-item write |
| 144 | Master Plan (Gantt) | FULL* [^clientside] | Client-side timeline from release/cycle/milestone dates | All three date sources REST-readable | Scope-item plotting blocked by #143's gap |
| 145 | Scorecard (KPI readiness) | OTA | `Customization.KPITypes.KPITypes`, `KPIFactory` | [probe12 §12.2] 11 KPI types readable by name (Automated Tests, Covered Requirements, Defects Fixed per Day, Passed Requirements, Passed Tests, …); `AddKPIType`/`RemoveKPIType` present; `KPIFactory.NewList('')` works (0 items — none defined in this sandbox) | **UPDATED 2026-08-13 (Probe 12)**: ~~Depends on KPI computation, absent from REST~~ retracted — REST stays `NO`, reachable read-only via OTA. Write/compute capability UNVERIFIED (no KPI item write-tested) |
| 146 | Entity assignment to Release/Cycle | UNVERIFIED | Same as Requirements #7, extended to test-sets/defects | Not probed for any entity type | |
| 147 | Libraries | OTA | none | Confirmed absent — zero resource-list/Swagger hits, 404s [probe3] | OTA support itself unconfirmed |
| 148 | Baselines | OTA | none | Same | |
| 149 | Create Baseline | OTA | none | Background-job wizard has no REST trigger | |
| 150 | Compare Baselines | OTA | none | Depends on baseline data, itself absent from REST | |
| 151 | Baseline exclusions note | N/A | none | Documentation-only fact | |
| 152 | Pinned test sets (pin/clear) | OTA | none | Depends on Baselines — duplicate of Test Lab #63/#64 | |
| 153 | Import/synchronise libraries | OTA | none | ALM Edition+ only; depends on Libraries, absent from REST | |

---

## 8. Cross-cutting Behaviors

### A. Filters & Views

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 154 | Filter tab | FULL | Core query grammar | [api-ref §4.1] | Cross-field OR impossible server-side (documented grammar limit, not a gap) |
| 155 | Cross Filter tab | PARTIAL | Relation-alias cross-filters | [api-ref §4.2] FULL for unambiguous pairs | Ambiguous relations need disambiguating alias; `>1` alias per type silently wrong |
| 156 | View Order tab | FULL | `order-by={f1,f2,…}` | [api-ref §4.3] multi-field supported | |
| 157 | Group tab (≤3 levels) | FULL | `groups/a,b,c` nested, plain JSON | Probe 47: three levels, counts = ground truth; built 2026-12-01 | |
| 158 | Copy/Paste Filter Settings | FULL | none — Alt-ALM's own filter-state serialization | | |
| 159 | Filtered trees marker behavior | FULL | client-side tree filtering | | |

### B. Favorites

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 160 | Favorites (filter+sort+view-type capture) | PARTIAL | `GET/POST favorites` | Confirmed [wave-1] | Full CRUD/permissions/Organize drag-reorder UNVERIFIED |

### C. Grids

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 161 | Select Columns | FULL | client-side | | |
| 162 | Drag reorder/resize | FULL | client-side | | |
| 163 | Multi-key sort | FULL | `order-by` supports multi-field server-side | [api-ref §4.3] | |
| 164 | ≤3-level grouping | FULL | server-side, `groups/a,b,c` | Same as #157 (probe 47) | |
| 165 | Update Selected bulk-edit | PARTIAL | Bulk `PUT ;type=collection` | Documented mechanism [api-ref §4.5], not independently probed this session | Same downgrade rationale as #106 |
| 166 | Alerts row indicators | OTA | `TDConnection.AlertManager.AlertList(<filter>)` | [probe12 §12.2] Works, count 0 (sandbox has no alerts); `GetFilterText()` returns a real filter over `TableName:ALERT, ColumnName:AT_ALERT_TYPE`; `DeleteAlert`/`DeleteAlertsByFilter`/`CleanAllAlerts` present | **UPDATED 2026-08-13 (Probe 12)**: ~~Depends on Alerts data, absent from REST~~ retracted — now aligned with sibling rows #109/#196/#197 (same underlying Alerts data; this row had been scored independently and inconsistently). Read-reachable only; write UNVERIFIED. Alt-ALM can still substitute its own notification model if preferred |
| 167 | Web Runner grid ceiling (25.1) | N/A | none | Documents OpenText's *own* web client's limitation | Not an Alt-ALM constraint — Alt-ALM builds its own grid against the same REST data desktop parity uses |

### D. Find/Replace & Search

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 168 | Find | FULL | client-side over fetched filtered set | | |
| 169 | Replace | FULL | client-side + `PUT` to persist | | |
| 170 | Text Search (project-wide FTS) | NO | none | Server FTS index, opt-in, confirmed absent from REST — same reconfirmation as #107 [no-verdict-recheck] | |
| 171 | Go-to-by-ID | FULL | `GET /{collection}/{id}` | | |
| 172 | Dedicated web go-to-entity page | UNVERIFIED | unknown | Mechanics never fetched/confirmed | Exp: capture stock 25.1 web client's go-to-entity network request |

### E. History, Versioning, Audit

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 173 | History tab | PARTIAL | `GET .../{id}/audits` | Confirmed present on 24 entity types [probe3]; coverage confirmed incomplete [probe4 §10] | Client-source column presence in payload UNVERIFIED |
| 174 | Versions tab (VC projects) | PARTIAL | `GET .../{id}/versions` | List confirmed to exist [api-ref §5]; check-out/check-in/undo write sequence never write-probed | |
| 175 | Entity baseline history | NO | none | Depends on Baselines, absent from REST | |
| 176 | Audit Log (Test Plan/BPT) | PARTIAL | Same `/audits` partial-coverage caveat as #173 | | |
| 177 | Version control UI (locks, Version Status, compare) | PARTIAL | `.../{id}/lock` (GET/POST/DELETE) + `.../{id}/versions` | Both sub-resources confirmed to exist [api-ref §5]; check-out/in write sequence + two-version compare never probed | |
| 178 | Checked-out-by-other warning | UNVERIFIED | lock-conflict response | Never probed | Exp: attempt to lock an already-locked entity, observe response |
| 179 | SHOW_CLIENT_SOURCE=Y config | UNVERIFIED | `site-params` (SA API) | Param CRUD confirmed [api-ref §6.9]; whether resulting audit entries expose the client-source field via REST is unconfirmed | Exp: set param, write, GET audits, inspect fields |

### F. Attachments

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 180 | Attachment types (File/URL/Snapshot/System Info/Clipboard) | PARTIAL | `POST .../attachments` | File type FULL (both upload forms confirmed working) | URL/Snapshot/System-Info/Clipboard as enforced server-side *types* UNVERIFIED — likely just filename/mimetype convention |
| 181 | Download and Open | FULL | `GET .../attachments/{name}` | Used to verify uploads throughout probing | |
| 182 | Upload Selected (push edited copy) | PARTIAL | `PUT .../attachments/{id}` | Documented generic-contract mechanism, not independently probed | |
| 183 | Save (attachment metadata) | PARTIAL | Same as #182 | | |
| 184 | Delete (multi) | FULL | `DELETE` + bulk `?ids-to-delete=` | Single-attachment delete exercised during probe cleanup | |
| 185 | Refresh | FULL | client-side re-`GET` | | |
| 186 | Per-attachment History | UNVERIFIED | `GET .../attachments/{id}/audits` (candidate, generic-contract pattern) | [probe11 §11.4] Sandbox contained no attachment to test against — endpoint never exercised. Not present in the offline resource-list, but that inventory has known false negatives (24-entity-type `/audits` pattern was itself missed there originally) | **UPDATED 2026-08-13 (Probe 11), downgraded from `NO`**: genuinely unverified, not confirmed absent. Exp: `GET .../attachments/{id}/audits` after P2 creates an attachment with at least one metadata edit |
| 187 | Description field with formatting+spell-check | PARTIAL | attachment `description` field present | Spell-check is Alt-ALM's own editor concern, not an ALM API matter | |
| 188 | Attach to Run/Step | PARTIAL | `POST .../runs/{id}/attachments`, `.../run-steps/{id}/attachments` | Generic contract applies identically [api-ref §5]; not separately probed on these two collections | |
| 189 | Legacy_Rich_Content.doc attachment | N/A | none | Word add-in-specific artifact | Not applicable to Alt-ALM's own editor |
| 190 | Image insertion via Insert Image button | FULL | Multipart `ref-subtype=1` upload + `<img src>` | [data-model §6][probe5/6] full flow confirmed end-to-end | |

### G. Rich-text Editing

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 191 | Rich-text Description/Comments | PARTIAL | `PUT` memo fields | [api-ref §7][probe4] storage+sanitizer fully characterized | Not byte-identical; compare canonicalized HTML |
| 192 | Toolbar inventory | N/A | none | Alt-ALM implements its own toolbar | Stock enumeration irrelevant to API feasibility |
| 193 | Memo UDF export from Word | N/A | none | Word add-in-specific limitation | |
| 194 | Live sandbox round-trip probing | N/A | none | Research-methodology recommendation, already executed (this document's source probes) | |

### H. Follow-up Flags & Alerts

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 195 | Follow-up flag | OTA | none | No dedicated REST source located | OTA support unconfirmed |
| 196 | Alerts (4 admin rules) | OTA | `TDConnection.AlertManager` | Confirmed absent from REST [probe3]; read-reachable via OTA — same evidence as #109/#166 [probe12 §12.2] | Alt-ALM could alternatively build its own notification engine; write UNVERIFIED |
| 197 | Clear per-record or globally | OTA | `AlertManager.DeleteAlert` / `DeleteAlertsByFilter` / `CleanAllAlerts` | Depends on Alerts; delete/clear methods confirmed **present** [probe12 §12.2] | Not write-tested — UNVERIFIED whether a delete call actually succeeds |

### I. Send by Email

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 198 | Send by email | N/A | `POST .../{id}/mail` exists but unresolved | Endpoint exists (19 types) but every attempted body shape failed [probe5/6][data-model §7] | Alt-ALM's own design sends its own mail instead |
| 199 | Async mail execution | N/A | none | Config-flag concern, not applicable to Alt-ALM's own mail path | |

### J. Export & Print

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 200 | Project Reports (templated export) | PARTIAL | `GET reports/{ID}?alt={mime}` | Same as #131/#118 | Create/design NO |
| 201 | No one-click grid export in classic ALM | N/A | none | Negative-finding documentation note | Alt-ALM builds its own client-side export trivially |
| 202 | Print | FULL | browser-native | No ALM API involved | |
| 203 | Wrong-product trap avoided | N/A | none | Documentation note, not a feature | |

### K. Permissions & Access Control

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 204 | Per-module C/U/D permission grid per group | PARTIAL | `GET /permissions`, `GET /permissions/metadata`, `GET /roles`, `GET domains/{d}/projects/{p}/groups` (SA API) | Read confirmed reachable, not SaaS-gated [api-ref §6.9]; **re-confirmed live** — all four return 200, including the category→sub-category permission tree and the five standard groups (TDAdmin, Project Manager, QATester, Developer, Viewer) [probe11 §11.2] | Write path for group permission grids UNVERIFIED |
| 205 | Data-hiding tab per group per module | OTA | `Customization.Modules` (`IsVisibleForGroup`/`VisibleForGroups`), `Customization.Permissions` (`CanModifyField`/`CanAddItem`/`CanRemoveItem`/`TransitionRules`), `Customization.UsersGroups` | [probe12 §12.2] 11 modules enumerable; `Permissions` and `UsersGroups` objects acquired | **UPDATED 2026-08-13 (Probes 11–12)**: ~~No REST enforcement/config surface identified~~ retracted — REST stays `NO` for a dedicated data-hiding endpoint specifically (though the broader group/role/permission structure IS REST-readable, see #204 [probe11 §11.2]); data-hiding itself is reachable via OTA. **Per-module enumeration detail still `UNVERIFIED`** — the per-item read needs the correct accessor arity (these are parameterized properties, same note as #18); write UNVERIFIED |
| 206 | CRITICAL TRAP: Viewer group bypass | N/A | none | Architectural note for Alt-ALM's own permission-mirroring logic | Not itself an API-reachable feature |
| 207 | Module Access grid | UNVERIFIED | SA API (178 ops) | Group/role endpoints exist; this specific control's endpoint unidentified | Exp: search SA Swagger for module-access operations |
| 208 | Site Admin Client Management | UNVERIFIED | SA API | Site-wide Web-Client gating control unconfirmed | |

### L. Workflow-script Dynamics (VBScript)

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 209 | Workflow-script field visibility (`Field.IsVisible`) | NO | none | **By design** — REST writes bypass workflow scripts entirely via `CLIENT_TYPES_BYPASS_REST_WF` [api-ref §6.8]; **verdict SURVIVED the 2026-08-13 NO-verdict recheck on direct OTA evidence** — `Customization.Workflow` exposes only `ProjectScriptsUpdated`/`TemplateScriptsUpdated` (dirty flags), no route to script content [probe12 §12.3] | Permanent, honest gap, now resting on direct evidence rather than inference |
| 210 | "Required" checkbox rendering | NO | none | Same bypass; same direct-evidence confirmation [probe12 §12.3] | Alt-ALM must independently enforce `Required=true` from field metadata |
| 211 | Field presence contract instability | N/A | none | Architectural/documentation signal | Not a feature with a verdict |
| 212 | Script Generators for defect dialogs | N/A | none | Desktop Project-Customization authoring tool | |

### M. User / Session Surfaces

| # | Feature | Verdict | API route(s) | Evidence | Notes |
|---|---|---|---|---|---|
| 213 | Masthead (switcher, username, Search, Tools, Help, Close) | FULL | `GET domains/projects` + session state | Mechanically trivial | |
| 214 | Global Search ("Quality Insight") | NO | none | Inferred absent from Text Search's FTS-index gap; same reconfirmation as #119 [no-verdict-recheck] | No dedicated cross-project search endpoint identified |
| 215 | Tools menu | PARTIAL | Customization = `GET customization/*` FULL | Task Manager/spell-config UNVERIFIED; "quick defect" = ordinary `POST defects` FULL | |
| 216 | Sidebar (module navigation) | FULL | none — Alt-ALM's own navigation shell | | |
| 217 | Pinned Items panel | UNVERIFIED | unknown | Same as Defects #111 | |
| 218 | My Settings/password | UNVERIFIED | `PUT site-users/{name}` (admin) | Admin-level user edit confirmed [api-ref §6.9]; self-service "my settings" endpoint distinct from admin CRUD unconfirmed | Exp: search Core customization + 178-op SA Swagger for a self-service profile endpoint |

---

## Conflicts resolved

Every conflict the UI inventory flagged as unresolved, plus two errors this task was directed to
correct in `alm-api-reference.md`:

1. **Design Steps API Write Path** (inventory Conflict 1) — **RESOLVED FULL.** `POST/PUT/DELETE
   design-steps` all work; `POST` returns 201 [probe4 §4]. Settled by Probe 4, contradicting the
   static doc's "Not applicable."
2. **Business Components REST Surface** (Conflict 2) — **RESOLVED OTA.** `GET /components` → 403
   (endpoint exists but forbidden); `GET /business-components` → 404 (absent). Settled by Probe 6. REST
   remains blocked, but Probe 8 shows the 403 was **not** a licence gate — over OTA, `ComponentFactory`
   is reachable and a component was created and deleted; the REST errors were structural
   (owner/subfolder requirements), and BPT is confirmed writable via the OTA sidecar [probe8].
3. **Test Resources File-Content REST** (Conflict 3) — **STILL UNVERIFIED.** Collections
   (`resources`/`resource-folders`) confirmed to exist; the file-content read/write mechanism itself
   was never write-probed this round. Not fully settled — see row #48/#49/#50.
4. **Copy/Paste Cross-project (Versions)** (Conflict 4) — **RESOLVED FULL\*.** The desktop UI's
   same-version/patch constraint is a session limitation, not an API one; a BFF with two authenticated
   project sessions can read-and-recreate via ordinary CRUD. Surprising capability gain over the stock
   client (rows #35, #101).
5. **Web Client Grid Capabilities (25.1 ceiling)** (Conflict 5) — **RESOLVED N/A.** This documents
   OpenText's own web client's ceiling, not a constraint on Alt-ALM, which builds its own grid against
   the same REST data used for desktop-parity features (row #167).
6. **History/Audit-Log REST Absence** (Conflict 6) — **RESOLVED PARTIAL**, refining the inventory's
   blanket "NOT-VIA-API." `GET .../{entity}/{id}/audits` **does exist** on 24 entity types [probe3],
   but coverage is confirmed incomplete — only status-field changes were logged; creates and memo PUTs
   produced no audit entry [probe4 §10]. Versions tab is separately PARTIAL (list works, write
   sequence unprobed).
7. **Releases/Cycles REST Availability** (Conflict 7) — **RESOLVED FULL.** `POST releases` and
   `POST release-cycles` both verified 201 [probe5][api-ref §6.7].
8. **Favorites REST** (Conflict 8) — **RESOLVED PARTIAL.** `GET/POST favorites` confirmed [wave-1];
   full CRUD/permissions remain UNVERIFIED.
9. **Update Selected Bulk Edit** (Conflict 9) — **RESOLVED PARTIAL**, one notch more conservative than
   the inventory's FULL claim. The bulk `;type=collection` mechanism is fully documented
   [api-ref §4.5] and structurally consistent with the verified single-write path, but the bulk
   endpoint itself was never independently write-probed this session — rows #106/#165.
10. **Pinned Items vs Favorites** (Conflict 10) — **RESOLVED as two distinct features.** Favorites =
    PARTIAL (REST-confirmed). Pinned Items = UNVERIFIED (no REST evidence located at all) — rows
    #111/#160/#217.
11. **`alm-api-reference.md` §6.1 "test-set parent-id discrepancy"** — **this is spurious, do not
    propagate.** The round-2 test-set create fixture's `parent-id` value is **`5`**, not `2` as the
    api-reference's prose states — an intermediate `test-set-folder` created earlier in the same probe
    run, not the root. `test-set-folders/0` = "Root" stands uncontested [data-model §2.1].
12. **`alm-api-reference.md` §9 multipart `ref-subtype=1` "open failure"** — **stale, do not
    propagate.** Round-3 confirms it **WORKS**: a hand-built multipart body (explicit boundary, CRLF
    discipline, file part last) → 201, 3/3 [probe6]. The round-2 failure was a PowerShell `-Form`
    constructor artifact, not a server limitation — row #190.

---

## Summary statistics

### By verdict (grand total, 218 rows)

| Verdict | Count | % |
|---|---|---|
| FULL | 54 | 25% |
| FULL* | 23 | 11% |
| PARTIAL | 50 | 23% |
| UNVERIFIED | 32 | 15% |
| NO | 13 | 6% |
| OTA | 29 | 13% |
| N/A | 17 | 8% |
| **Total** | **218** | 100% |

**Updated 2026-08-13 (Probe 9):** row #45 (New/Insert Parameter) moved PARTIAL → FULL — the
`step-parameters` gap that kept it at PARTIAL is closed over REST. FULL 53→54, PARTIAL 51→50; the
FULL+FULL*+PARTIAL sum is unchanged.

**Updated 2026-08-13 (Probes 11–12, NO-verdict recheck):** starting from FULL 54 / FULL* 22 / PARTIAL 50
/ UNVERIFIED 31 / NO 21 / OTA 23 / N/A 17 (= 218), eight rows changed verdict, all originating from `NO`:

- #18 → `FULL*`: NO 21→20, FULL* 22→23
- #129, #132, #133, #145, #166, #205 → `OTA` (six rows): NO 20→14, OTA 23→29
- #186 → `UNVERIFIED`: NO 14→13, UNVERIFIED 31→32

Net: **NO 21→13** (−8), **FULL* 22→23** (+1), **OTA 23→29** (+6), **UNVERIFIED 31→32** (+1). FULL,
PARTIAL, and N/A are unchanged at 54 / 50 / 17. New total: 54+23+50+32+13+29+17 = **218** (unchanged,
verdicts moved, no rows added or removed).

**"Achievable" (FULL + FULL* + PARTIAL) = 54 + 23 + 50 = 127 of 218 rows (58.3%)**, up from 126/218
(57.8%) because #18 moved into the `FULL*` bucket. **Caveat**: unlike the rest of the `FULL*` bucket,
row #18's classification assumes a one-time OTA capture of the Testing Policy matrix (admin config,
changes rarely) per project — it is not purely-REST the way #13/#14 are. See row #18 and
`implementation-plan.md` P2 for how this is scheduled without making the feature depend on the OTA
sidecar being deployed at runtime.

**Practical impact of the OTA spike (2026-08-13, `live-probe-log.md` Probe 8) and the NO-verdict
recheck (2026-08-13, Probes 11–12):** of the 218 features, **29** `OTA`-verdict rows (up from 23) **are
implementable** on this deployment via the OTA sidecar — the SaaS SSO front door is not an obstacle
when ALM's own deployed client is used (see callouts above) [probe8][probe12]. The REST-only achievable
count is **FULL + FULL* + PARTIAL = 127 of 218 rows (58.3%)** — the `OTA` rows are still never counted
there, since REST itself still cannot reach them — but they are no longer closed: they are a real,
buildable path gated on standing up the Windows-only 32-bit OTA sidecar (ADR 0003), not on an
unreachable target. **Of the 29 OTA rows, the original 23 (Probe 8) include write-verified BPT
create/delete; the 6 added by Probe 12 are confirmed read-reachable only — write capability on those
six is `UNVERIFIED`** ("write test not yet run"), per the read/write distinction called out in the
Probe 12 callout above.

### By module

| Module | Rows | FULL | FULL* | PARTIAL | UNVERIFIED | NO | OTA | N/A |
|---|---|---|---|---|---|---|---|---|
| 1. Requirements | 31 | 9 | 8 | 8 | 4 | 1 | 1 | 0 |
| 2. Test Plan+BPT+Resources | 28 | 8 | 2 | 2 | 8 | 2 | 5 | 1 |
| 3. Test Lab | 25 | 5 | 1 | 4 | 8 | 1 | 5 | 1 |
| 4. Test Runs | 11 | 2 | 3 | 6 | 0 | 0 | 0 | 0 |
| 5. Defects | 28 | 11 | 3 | 6 | 1 | 2 | 3 | 2 |
| 6. Dashboard/Analysis | 16 | 1 | 5 | 4 | 1 | 2 | 3 | 0 |
| 7. Releases/Management | 14 | 1 | 1 | 2 | 2 | 0 | 7 | 1 |
| 8. Cross-cutting | 65 | 17 | 0 | 18 | 8 | 5 | 5 | 12 |
| **Total** | **218** | **54** | **23** | **50** | **32** | **13** | **29** | **17** |

**Updated 2026-08-13 (Probes 11–12):** Module 1 (Requirements) NO 2→1, FULL* 7→8 (#18). Module 6
(Dashboard/Analysis) NO 5→2, OTA 0→3 (#129, #132, #133). Module 7 (Releases/Management) NO 1→0,
OTA 6→7 (#145). Module 8 (Cross-cutting) NO 8→5, OTA 3→5, UNVERIFIED 7→8 (#166, #205 → OTA;
#186 → UNVERIFIED). Every column total above still ties to the grand-total row.

### Headline findings

**Surprisingly possible:**
- `design-steps` full write CRUD (POST/PUT/DELETE) — the static doc's "Not applicable" is simply
  wrong on this server.
- `requirement-coverages` and `req-traces` (requirement traceability) — both contested/believed-absent
  for years, both work cleanly.
- `milestones` full CRUD under a release — flips the earlier "PPT is NOT-VIA-API" belief, though
  KPIs/scope-items remain absent.
- Manual test-run execution end-to-end via REST alone (Fast_Run synthesis + run-step auto-copy +
  status mirror) — no OTA needed for the core generator use case.
- Embedded rich-text images end-to-end via REST (multipart `ref-subtype=1` + absolute-URL/`data:`
  `<img src>`).
- Cross-project copy/paste is achievable *better* than the stock desktop client (no version/patch
  coupling) simply because Alt-ALM isn't bound by the desktop UI's single-session model.
- Site Admin user management is fully automatable — solves the sandbox's single-user realism problem
  without any manual admin step.
- **`step-parameters`/test-parameter definition (RETRACTED from "honestly impossible" below, 2026-08-13,
  Probe 9)** — a missed `test-parameters` collection defines the parameter object directly, and the
  `step-parameters` failures were a `parent-id` shape bug, not a real gap. Both entities, both creation
  routes, and setting a default value are all `[probe9]`-verified working over REST — see row #45 and
  the Generator-impact appendix.
- **Six `NO` verdicts became `OTA`, and one became `FULL*`, in the 2026-08-13 NO-verdict recheck
  (Probes 11–12)** — Analyze/Analyze and Apply to Children (#18) turned out to be a documented lookup
  table, not a hidden algorithm, and the table itself (`Customization.RBT`) is OTA-readable. Scorecard/
  KPI (#145), report-template authoring (#132/#133), Business View graphs (#129), Alerts row
  indicators (#166, now aligned with siblings #109/#196/#197), and data-hiding/permissions (#205) are
  all OTA-read-reachable via `Customization.*` sub-objects [probe12]. **All six are read-only
  confirmations — write capability is `UNVERIFIED`** for every one of them. See `_raw/no-verdict-
  recheck.md` for the web-research trail and `live-probe-log.md` Probes 11–12 for the live evidence.

**Honestly impossible (or OTA-only, unconfirmed):**
- ~~`step-parameters` (test-parameter value definitions) — no REST creation path found after 5 informed
  attempts across two rounds; the underlying "Test parameter" object has no discoverable REST-creatable
  form.~~ **RETRACTED — see the "Surprisingly possible" bullet above [probe9].**
- Business Components/BPT — REST-blocked (403 / 404 absent, not a licence gate); **verified reachable
  and writable via the OTA sidecar** [probe8].
- Libraries, Baselines, Follow-up flags, Timeslots, Purge-runs — all confirmed absent from the
  1,111-operation resource-list inventory (REST). Alerts and KPI types are also REST-absent, but
  **confirmed OTA-read-reachable** [probe12 §12.2] — see rows #109/#166/#196/#197 (Alerts) and #145
  (KPI types); write capability is `UNVERIFIED` for all of them.
- Workflow-script field visibility/required-ness — REST writes bypass workflow scripts *by design*
  (`CLIENT_TYPES_BYPASS_REST_WF`); this is not a probing gap, it's an architectural fact Alt-ALM must
  design around (independent field-metadata-driven validation). **Confirmed on direct OTA evidence**
  in the 2026-08-13 recheck — `Customization.Workflow` exposes only dirty-flag properties
  (`ProjectScriptsUpdated`/`TemplateScriptsUpdated`), no route to script content [probe12 §12.3] —
  this verdict rests on evidence now, not just inference.
- Risk export to Word (#20), Live Analysis tab/graphs (#83/#134), Text Search (#107/#170), Global
  Search (#119/#214) — all independently reconfirmed absent from REST and OTA in the 2026-08-13
  recheck [no-verdict-recheck]: desktop-local Word-COM automation, session-transient charts with no
  persistence surface, a DB-schema-level opt-in FTS feature, and a separately-branded legacy add-in,
  respectively. None were re-probed live (not recommended — see `_raw/no-verdict-recheck.md`'s
  "Recommended probe order" section), so this reconfirmation is web-research-only, one layer short of
  the direct-evidence bar the other rows above meet.
- Direct `POST runs` — fails definitively (8/8 attempts); the entire Test Lab execution chain depends
  on the Fast_Run indirect route.
- Entity History/Audit is only partially exposed — status-field changes are logged, but creates and
  rich-text edits are invisible. Alt-ALM's own change-tracking cannot rely on ALM's audit trail alone
  if full provenance is required.

---

## Generator-impact appendix

The record generator's full creation chain — **requirements → releases/cycles → tests → design-steps →
test-sets → instances → runs (Fast_Run) → defects → links** — maps to this matrix as follows:

| Chain step | Verdict | Row(s) | Generator implication |
|---|---|---|---|
| Requirement create | FULL | #1 | Standard, deterministic field order required (`name`→relational ids→type/subtype last) |
| Release / cycle create | FULL | #141 | Cycle dates must fall inside the parent release's window — server-enforced, will 500 otherwise |
| Test create | FULL | #33 | Root test-folder is project-specific — discover via `parent-id[0]` query at runtime, never hardcode |
| Design-step create | FULL | #39 | Works, but any free text the generator did not author as deliberate markup should be HTML-entity-encoded before write (sanitizer risk, see below) |
| `<<<param>>>` tokens in step text | FULL (as Route B) | #45 | **Must be HTML-entity-pre-encoded** (`&lt;&lt;&lt;name&gt;&gt;&gt;`) or the sanitizer mangles them to `<<>>`. Registers a `test-parameter` as a side effect [probe9], but the generator should prefer Route A (direct `test-parameters` create, below) since it is deterministic and does not depend on text-parsing |
| `test-parameter` define + `step-parameters` value record | **FULL** | #45 | **RETRACTED prior OTA verdict (Probe 9).** Route A: `POST tests/{testId}/test-parameters` with `name`+`ref-count` → 201 (`parent-id` from URL, read-only in body). Then `POST step-parameters` with `parent-id` = the new `test-parameter`'s id → 201 for `used-by-owner-type ∈ {design-step, test}`. `PUT test-parameters/{id}` with `default-value` → 200 (REST can do this; OTA cannot — `"Invalid field type definition"` [probe8]). **Write hazard**: `ref-count` is metadata `editable:false, required:false` but 500s as `"missing required field TP_REF_COUNT"` if omitted — send it anyway [probe9] |
| Requirement-coverage links | FULL | #15/#16 | One `test-config-coverages` row auto-creates per link — do not also POST it directly |
| Test-set / test-set-folder create | FULL | #60 | Root = id 0 "Root" |
| Test-instance create | FULL | #68 | `cycle-id` = **test-set** id (legacy-naming trap, not a release cycle) |
| Run creation | **FULL\*** | #72/#87/#88 | **Only reachable via `PUT test-instances/{id}.status`** synthesizing a `Fast_Run_<...>` record — direct `POST runs` fails definitively. Run name is server-generated and cannot be overridden. Run-steps auto-copy from design-steps (verified), but do not auto-aggregate status from step to run or vice versa (unverified beyond one directional case) |
| Defect create | FULL | #96 | Flat list, no hierarchy field |
| Defect-links | FULL | #122 | Confirmed for `second-endpoint-type` ∈ {`defect`, `requirement`} only — `test`/`run`/`test-instance` targets UNVERIFIED, do not assume they work |
| Rich-text / memo content generally | PARTIAL | #26/#191 | Storage is a full `<html><body>` document, sanitized on write (implicit `<tbody>`, whitespace pretty-print, `<script>` stripped) — round-trip fidelity tests must canonicalize, never compare bytes |
| Embedded images in rich text | FULL | #190 | Two working paths: (1) octet-stream+`Slug` upload + absolute-URL/`data:` `<img src>`, or (2) proper multipart `ref-subtype=1` upload. **Bare filename or relative `src` silently loses the attribute** — never generate those |
| Requirement→release/cycle assignment (`target-rel`/`target-rcyc`) | UNVERIFIED | #7 | Write path (direct multivalue field PUT vs. separate join collections) is unresolved — do not build generator logic on an assumed mechanism until probed |
| UsersList-typed fields (owner/detected-by/etc., 77 fields) | (infrastructure) | — | Sandbox had only 1 project user; Site Admin API can seed dummy users (`POST site-users` + `POST .../projects/{p}/users`), fully automatable — do this before generator realism testing |
| Every write above | (cross-cutting hazard) | — | **Deterministic field order is a hard requirement** (wrong JSON member order → opaque 500s) and **HTTP 500 is not proof of no-commit** (one 500 silently committed a row) — the generator's write layer must always verify-by-GET after any non-2xx response before retrying |

**Bottom line for the generator spec**: the full happy-path chain (requirement → release/cycle → test →
design-step → test-set → instance → Fast_Run → defect → links **→ test-parameters/step-parameters**) is
achievable end-to-end via documented REST. **UPDATE 2026-08-13 (Probe 9): the generator's one remaining
hard gap — `step-parameters`, i.e. parameterized-test data generation — is CLOSED over REST.** The
paragraph above (superseded) treated it as OTA-dependent; that was wrong (§ retraction above, row #45).
The generator can author parameters, default values, and per-step values end-to-end via documented REST
alone, with no OTA dependency and no scope-out required.
