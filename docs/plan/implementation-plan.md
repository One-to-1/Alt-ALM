# Alt-ALM — Implementation Plan

Status: Draft, lead-decision-bound. Follows the phasing skeleton (P0–P6) in
[`_lead-decision-brief.md`](_lead-decision-brief.md) exactly — this document elaborates each phase, it
does not restructure the sequence. Feature scoping is sourced from
[`docs/research/feasibility-matrix.md`](../research/feasibility-matrix.md) (cited as `matrix #N`);
write-hazard and gap detail from [`alm-api-reference.md`](../research/alm-api-reference.md) (`api-ref
§N`) and [`alm-data-model.md`](../research/alm-data-model.md) (`data-model §N`); ground truth from
[`live-probe-log.md`](../research/live-probe-log.md) (`probe log`). Constraints carried from
`CLAUDE.md`: documented REST (+ OTA/COM fallback) only; `Secrets/` never read/logged; writes go to
**enrolled** projects (the sandbox-only rule was lifted by the user on 2026-08-18 — enrolment is the only
control; the generator keeps its own, separate allowlist); `UNVERIFIED` claims stay labelled. No dates or estimates —
phases are ordered, not scheduled. Architecture detail lives in [`architecture.md`](architecture.md);
generator field/content detail in [`data-generator-spec.md`](data-generator-spec.md).

Every phase ends with the **sandbox contract-test gate**: writes made against the sandbox during that
phase's contract tests use the `ALTALM-*` name prefix (probe convention, `probe log`), and tests assert
on the **delta** of a before/after snapshot (`scripts/probe/probe_state.py`), never on absolute counts.
⚠️ **Corrected 2026-11-26:** this gate used to require cleanup in `finally` plus a zero-survivor orphan
sweep. **Cleanup-by-deletion was retired by the user on 2026-08-20** — records are kept and attributed
by the snapshot diff, which also catches a 5xx that committed without returning an id. Wherever a phase
below still says "cleanup in `finally`", this paragraph supersedes it. (The generator's own
user-facing cleanup feature, `data-generator-spec.md` §2.6, is a product feature and is unaffected.)

---

## Status and replan — 2026-11-26 (read this first)

A plan review against the code and probe log (`plan-review-2026-11-26.md`) found the phase map no
longer described the work. This section is now the authority on **order and status**; the phase
sections below keep their scope detail, corrected in place where it was wrong.

| Phase | Status | What is actually left |
|---|---|---|
| P0 Foundations | ✅ Complete (2026-08-13) | — |
| P1 Read-only Alt-ALM | ✅ Feature-complete (2026-08-18) | — (it also absorbed rich-text *display* from P5) |
| P2 Write core | ✅ Complete (2026-12-01) | — (risk writes + Analyze, multi-level group, cross filter, field filters, saved views, bulk update, parameter editing all built) |
| **D Deployment track** | ✅ Complete (2026-12-03) | D1 2026-11-26; D2/D3 the office server (2026-12-02, `docs/deploy.md`: one origin, boot-time tasks as SYSTEM, Secrets ACL'd); D4 runbook in `docs/deploy.md` (2026-12-03) |
| P4a Generator over the existing write path | ✅ Complete (2026-11-30) | — |
| P3 Test Lab + planning | ✅ Complete (2026-12-02) | — |
| P4b Generator: Test Lab branch | ✅ Complete | — |
| P5 Rich content | ✅ Complete | — (memo editor, images, generator rich text) |
| P6 Optional + hardening | 🟡 Mostly done | Built: OTA sidecar (on the office server), VC check-in/out, favorites, Similar Defects, Analysis View + graphs, Dashboard View, Business Models, Test Resources. **Not built**: alerts/follow-up flags, scorecard/KPI, report templates, data-hiding, timeslots, pinned test sets, mail (several are OTA read-verified only - Q39) |
| P7 Landing page, design, key rotation, Libraries | ✅ Built (polish pass left) | ✅ P7a glass (slate + indigo); ✅ P7b all six homepage cards (slice 5 = connection health, #85, 2026-12-08); UI critique fixes #74–#84 incl. browser Back and resizable columns; ✅ P7d Libraries (read-only panel over the sidecar, 2026-12-09); ✅ P7c key rotation from the portal (user: anyone may change it, nobody can read it, 2026-12-09). **Left**: the Firefox polish pass — full list in `whats-left.md` |

_Table refreshed 2026-12-09; the row text below this table is the 2026-11-26 replan, kept for its reasoning._

**Order:** D1 ✅ → P4a → P2 remainder → P3 → P4b → P5 → P6. D2–D4 land whenever the office server is
set up; none of them blocks P4a.

**Why the generator moved up (decided 2026-11-26; the user delegated the call).** P4 depended on P3
only for its Test Lab branch. Releases/cycles/milestones, requirements and traces, tests with design
steps and parameters, defects, and every link type the generator needs are writable **today** through
`AlmWriteClient` — the path the UI uses, which already carries ordered serialization, verify-by-query
and `AlmKnownRefusals`. Building it now delivers the second product without waiting on Test Lab, and
it is the first thing that will exercise the write path at volume, which nothing does yet. The P2
remainder is smaller UI work that loses nothing by waiting.

### D — Deployment track (added 2026-11-26)

**Decision (user, 2026-11-26):** one Windows server on the **office LAN**, used by the whole office,
with **one shared API key**, against a **dev/qa/test** ALM instance. No Alt-ALM login. Accepted
consequences and revisit triggers: ADR 0004 Addendum 2, risk R22. The BFF therefore listens on the LAN
and must **not** be bound to `127.0.0.1`.

- ✅ **D1 — DONE 2026-11-26** (`RequestOriginGuard`; 43 unit cases + 2 MockMvc; verified live — a real
  Firefox `fetch` and a hidden-form multipart post from another origin were both refused, the app's own
  writes through the Vite proxy were not). Reviewed by a 4-lens adversarial workflow, whose 9 upheld
  findings were fixed — chiefly a **Host check, on by default**, against DNS rebinding (below).
  **D1 — Origin check on writes (do first).** Refuse any non-GET request whose `Sec-Fetch-Site` is
  `cross-site`, or whose `Origin` is present and is not the app's own origin. The LAN decision covers
  office *users*; it does not cover an outside website making an office browser post to the BFF —
  `POST …/attachments` is `multipart/form-data`, a CORS "simple" request that needs no preflight. Test:
  a cross-site multipart POST is refused, a same-origin one is not. (Reasoned from the code, not
  demonstrated — the test is the demonstration.)
- **D2 — One deployable.** Spring Boot serves the built SPA as static resources: one origin, no CORS
  configuration (Q42, ADR 0001 Addendum 1).
- **D3 — Windows service.** Run the jar as a service on the server; configuration and `Secrets/` live
  outside the jar, readable only by the service account; actuator stays health-only. Set
  `alt-alm.security.allowed-hosts` if users will reach the server by any DNS alias — by default only
  the machine's own names (hostname, FQDN, interface IPs, loopback) are accepted, and any other name
  gets a 403 `unknown-host` on every page. That check is the DNS-rebinding defence; `*` disables it.
- **D4 — Operator note.** A short runbook: how to enrol or remove a project, how to rotate the key, how
  to add a server name to `alt-alm.security.allowed-hosts`, and a plain statement that everyone on the
  LAN can write to every enrolled project.

**Not in this track, by decision:** an Alt-ALM login or per-user identity. If Alt-ALM is ever reachable
from outside the office network, or a production ALM instance is enrolled, that becomes a prerequisite
again.

---

## P0 — Foundations

**Objective**: stand up the BFF skeleton, session/auth handling, metadata service, and a fixtures-only
test harness — no UI, no live writes.

**In scope**: auth handshake (`oauth2/login` one-step flow, `api-ref §2.1`), XSRF header injection on
every non-GET (`api-ref §2.2`), session keepalive (`PUT/GET site-session`, `api-ref §2.2`), pooled
single-service-account session manager behind an interface (D4), per-project metadata caching layer
(`customization/entities/{entity}/fields`, `api-ref §6.8`) with explicit invalidation (D5), the
write-safety component's skeleton (D7) — ordered serialization and 5xx-verify-by-query are designed
here even though no entity CRUD exists yet.

**Out of scope**: any SPA screen, any entity CRUD, generator, OTA bridge.

**Key technical tasks**:
- Repo scaffolding (Spring Boot BFF, React+TS SPA shell, per D2) and CI pipeline running unit +
  fixture-based tests on every commit (see `test-strategy.md`).
- Session manager: one service-account API key from `Secrets/ALM_API_credentials.json` (path
  reference only, `CLAUDE.md`), pooled sessions, keepalive scheduling, idle-timeout awareness
  (`REST_SESSION_MAX_IDLE_TIME` default 60 min, `api-ref §2.2`).
- Metadata service: fetch + cache field descriptors, list bindings, requirement/test-subtype tables
  at runtime; never hardcode List-Ids or root ids (`data-model §2.1`, `api-ref §6.8`).
- Write-safety component skeleton: deterministic `Fields`-array ordering utility, XSRF header
  injector, 5xx→verify-by-query retry stub (`api-ref §3.2–3.3`) — unit-tested now, wired to real
  writes in P2.
- Fixtures-based harness reading `tests/fixtures/` (already captured, redacted) for
  metadata-parsing/envelope tests with no server needed.

**Dependencies**: none.

**Exit criteria — ALL MET (2026-08-13). P0 is complete.**

- ✅ **BFF authenticates against the sandbox and holds a keepalive session** — `AlmAuthClientContractTest`
  green against the live sandbox (probe 13).
- ✅ **Metadata service returns cached field descriptors for all 15 probe-known entity types**
  (`data-model §1`) — `AlmMetadataCache` (project-scoped, explicit invalidation, single-flight, no TTL)
  over `AlmMetadataClient`. Verified live: **15 entities, 432 fields, all 8 types, no unknown type** —
  the 432 independently reproduces the original probe's count.
- ✅ Fixture test suite green in CI (20 cases over all 15 entities, no server, no credentials).
- ✅ Write-safety unit tests (field-order regression) green.
- ✅ Spring bean wiring via `@ConfigurationProperties` (`AlmProperties` + `AlmConfiguration`);
  the context starts with **no ALM contact** — the pool logs in lazily on first borrow.

**Sandbox contract-test gate**: ✅ **done** — session lifecycle contract test (login →
is-authenticated → project reach → keepalive → pool → teardown). No entity writes, so
`ALTALM-*`/cleanup are N/A — but the suite still runs the orphan sweep as an **assertion**, because
the one deliberately-rejected POST it makes (the XSRF-missing negative case) is only *argued* not to
commit. Tagged `contract`, excluded from CI via Surefire `excludedGroups`, opt in with `-Pcontract`,
skips when `Secrets/` is absent.

---

## P1 — Read-only Alt-ALM

**Objective**: metadata-driven grids/forms (read paths) for requirements, tests, defects; the Core
query builder; paging; tree navigation with runtime root discovery.

**In scope** (`matrix` rows): requirements tree/grid #8, #9, #27, #28, #31; test-plan tree/grid #37,
#38, #58, #59; defect grid/detail-read #97, #99 (read side), #113, #114, #116; cross-cutting grid/find
#154, #156, #158, #159, #161–164, #168–172; test-lab/runs read-only views #79, #84, #94, #95 (grid
reads only — no write flow yet); root discovery per `data-model §2.1` (requirements=0, test-folders=2
"Subject" project-specific, test-set-folders=0 "Root", release-folders UNVERIFIED — see deferred
probes below).

**Out of scope**: any write, rich-text editing (display renders canonicalized HTML only), Test Lab
execution flow, generator.

**Key technical tasks**:
- Core query-string builder: curly-brace grammar, field/condition escaping caveats (no documented
  Core null-test or delimiter-escaping rule — `api-ref §4.1`, flag as risk not silently "handled"),
  cross-filter alias disambiguation (`api-ref §4.2`), multi-field `order-by` (`api-ref §4.3`).
- Paging: `page-size`/`start-index` (1-based); `REST_API_MAX_PAGE_SIZE`=2000 is a **silent cap** on
  Core (`api-ref §4.4`) — grid must detect and surface a "more results than shown" state rather than
  trusting `TotalResults` against a capped page.
- Tree navigation: client-side walk over `parent-id` per entity (no server-side breadcrumb/path
  field — `matrix #27`); runtime root discovery, never hardcoded roots (D5, `data-model §2.1`).
  ⚠️ **Use the corrected rule: `{parent-id[-1]}` first, fall back to `{parent-id[0]}`.** The rule
  this plan previously specified (`{parent-id[0]}` alone) works for only 2 of the 6 trees and
  **silently returns `Recycle Bin` as the root of `test-set-folders`** — HTTP 200, one row, looks
  correct (probe 15 §15.1, R16). All six roots are now verified, including release-folders.
- Metadata-driven grid/form renderer registry keyed off the 8-type system (D5, `api-ref §8`).
- Group-by view: **the client-side aggregation fallback is no longer required** (probe 15 §15.2).
  Plain `application/json` on `groups/{field}` already returns `size` (the group count) and
  `expression` (the filter that drills into the group), which is everything the Group tab needs — so
  implement it server-side against plain JSON (`matrix #157/#164`). Do **not** use
  `schema=alm-web` for it: the dialect adds nothing here, and adopting it elsewhere is R15.

**Dependencies**: P0 (session manager, metadata service).

**Exit criteria**: grids render live for requirements/tests/defects against sandbox metadata; query
builder has unit tests for filter/sort/cross-filter grammar; tree navigation works against sandbox
fixtures and a live smoke read; page-size-cap behavior has a regression test.

**Sandbox contract-test gate**: read-only smoke tests against the sandbox (no writes — `ALTALM-*`
prefix/cleanup/orphan-sweep N/A); verify query grammar returns match expected row sets for known
sandbox content.

**Deferred probe — ✅ DONE 2026-08-14 (probe 15, `scripts/probe/probe-grids{,-2}.ps1`).** Three
results, two of which changed this phase's plan:

1. **`alm-web` dialect** — settled (Q2/R11 closed). Group-by goes server-side on plain JSON; the
   dialect's flat-entity body on ordinary collection reads is tempting but undocumented there → R15,
   not adopted.
2. ⚠️ **Root discovery was wrong in this plan** — `{parent-id[0]}` resolves only 2 of 6 trees and
   silently returns `Recycle Bin` for `test-set-folders`. Corrected rule above; R16. Release-folder
   root also now verified (id=1 `Releases`), closing a long-standing UNVERIFIED.
3. **Paging** — the 2,000 bound is server-stated, **`page-size=max` exists** (previously unknown),
   out-of-range returns **404 not 400**, and `page-size=0` reports `TotalResults=0` on a non-empty
   collection. Whether over-cap is *silently clamped* is still UNVERIFIED — untestable until there
   is data (Q45).

✅ **Phase-validation resolved (probe 16, Q45).** The sandbox holds 0 tests and 0 defects, but the
user granted **read-only access to the tenant's other projects** on 2026-08-14, and one of them
(`PROJECT-5`) holds 233 requirements / 129 tests / 80 defects / 227 test-instances / 178 runs. P1
validates against live data **without** the record generator, which stays a P4 concern for write
testing. Real project name is in git-ignored `Secrets/alm-read-projects.json`.

*(Historical — P1's constraint. Writes arrived in P2 and the sandbox-only rule was lifted on
2026-08-18; `ApiIsReadOnlyTest` now asserts every write routes through `AlmWriteClient`.)*
⚠️ **Read-only means read-only, and it is a code constraint, not a convention.** The BFF must refuse
non-GET requests to any project other than the designated sandbox, using the same explicit-allowlist
mechanism the generator already requires (`CLAUDE.md`). These are other teams' live projects in the
same tenant. Additionally: **their data must never enter the repo** — no names, requirement text,
owners or field values in fixtures, logs or docs; counts and shapes only, pseudonymized. The sandbox
may be **seeded** from that data (user-authorized), but a seeded record is sandbox state, not a
committed artifact.

**Add to this phase's scope as a result**: a bounded **retry on 5xx reads** (Q46). A plain `GET`
returned HTTP 500 once and never reproduced; a grid must not surface a transient read failure as a
hard error. This is distinct from — and additional to — the existing 5xx-on-write verify-by-query
rule.

### Added to P1 scope 2026-08-17 — the module left rail (user request)

Reproduce ALM's left navigation rail, grouped as the stock client groups it:

| Group | Items | Alt-ALM status |
|---|---|---|
| — | My Homepage | **Not built.** No backing read; would be an Alt-ALM construct, not an ALM one |
| Dashboard | Analysis View, Dashboard View | **Not reachable via REST.** `BusinessViews` (37) + `GraphBuilder` and `ReportProjectTemplates` (79) are **OTA-readable only** (probe 12), so this depends on the P6 sidecar |
| Management | Releases, Libraries | **Releases: buildable now** (`releases`, `release-cycles`, `release-folders` — root id 1 verified, probe 15). **Libraries: not reachable** — libraries/baselines are absent from REST (`CLAUDE.md`) |
| Requirements | Requirements, Business Models | **Requirements: done.** Business Models: `bpm-folders` is on the collection allowlist but untried; BPT components are REST-403 and OTA-only (probe 8) |
| Testing | Test Resources, Test Plan, Test Lab, Test Runs | **Test Plan / Test Lab / Test Runs: read paths exist** (`tests`, `test-sets`, `test-instances`, `runs`). Test Resources: untried |
| Defects | Defects | **Read path exists** |

⚠️ **The rail is a capability claim, and most of it is not backed yet.** Rendering the full ALM rail
as live links would advertise six modules Alt-ALM cannot open, which is the single most misleading
thing this UI could do — a user clicking "Libraries" would get an error for a feature that is not
merely unbuilt but **unreachable over the documented API**. So:

- Items with a working read path are navigable.
- Items that are unbuilt-but-buildable render **disabled with a "not yet" affordance**.
- Items gated on the OTA sidecar render disabled and say **why**, tied to the capability flag ADR
  0003 already requires — they must not silently look like ordinary unbuilt features, because they
  will still be unavailable in any deployment without the Windows sidecar.
- Nothing in the rail is a dead link.

This is deliberately a *presentation* task over the existing read paths, not new API surface. The
one genuine addition is the capability-state model the rail needs to render honestly, which P6's
sidecar work would otherwise have had to invent later anyway.

### Added to P1 scope 2026-08-17 — one tab per Memo field in the detail pane (user request)

ALM gives **each Memo / multi-line-text field its own tab**, which is what the reference screenshots
show: `Description`, `Comments`, `Rich Text`, `Draft/Rejection Reason`, `RTM Addl Info` are not
fixed sections — they are that project's memo fields, rendered one per tab, beside system tabs
(`Attachments`, `History`, `Revision History`, `Signatures`).

✅ **IMPLEMENTED 2026-08-17.** The original wording of this item understated the problem. It said
Alt-ALM "collapses all memo fields into a single Description tab"; in fact the tab only rendered
when the *selected record* happened to have memo content, so on most records **memo fields were
invisible entirely** — no tab, no mention, no way to tell the fields existed. The user reported it
as "there is no Description tab or anywhere that shows MLT fields", which was accurate.

Verified against live metadata: this project defines **9 MEMO fields** — `comments`, `description`,
`request-note`, `rbt-analysis-result-data`, `rbt-analysis-setup-data`, `rbt-assessment-data`,
`req-rich-content`, `vc-checkin-comments`, `vc-checkout-comments` — whose labels are exactly the tab
names in the reference screenshots (Comments, Description, PPM Request Note, …, Rich Text). They are
returned by both the collection and detail reads and are genuinely populated (`description` on
127 of 233 requirements), so nothing was missing from the API.

- **Metadata-driven, no hardcoded tab list** (ADR 0005). The tab set is "every field of type
  `MEMO` that this project defines", and the tab label is that field's own label — the same rule
  that made `owner` render as "Author" in one project and "Initiator" in another.
- **Tab order follows metadata order**, with `description` first when present, since that is ALM's
  own lead tab.
- **Empty memo fields still get a tab** (ALM shows them), but the tab is marked empty rather than
  silently omitted — omitting it makes the field look absent from the project rather than blank on
  this record.
- *(Superseded 2026-08-18: rich text renders, sanitised in the browser — probes 27, 37; see the next section.)* Rendering stays **plain text**, not HTML: memo bodies are a full `<html><body>` document and the
  sanitiser's allowed set is deployment-specific (`CLAUDE.md`), so real rich-text display remains a
  P5 concern. The tabs are the structure; P5 fills them in.
- ⚠️ **Read-only.** These are text *editors* in ALM. P1 renders; editing is P2/P5.

The system tabs (`Attachments`, `History`, `Revision History`, `Signatures`) are **not** in P1:
attachments and audit history are separate reads, and audit coverage is known-partial
(`api-ref §9`). The tab strip should not show tabs it cannot fill.

### Added to P1 scope 2026-08-17 — the entity detail tab strip (user request)

ALM's Requirement Details dialog carries a left-hand tab rail beyond the field form:

`Details` · `Rich Text` · `Attachments` · `Linked Defects` · `Requirement Traceability` ·
`Test Coverage` · `Risk Analysis` · `Business Models Linkage` · `History`

**Probe 21.6 established that this set is API-derivable**, which is what makes it P1 work rather
than a guess: `GET …/customization/entities/{entity}/relations/` returns each relation with a
`Label` that is literally the stock tab name, plus the `TargetEntity` collection to read.

| Tab | Source | Backing read |
|---|---|---|
| Details | field metadata | `active ∧ visibleInWebUI` (an approximation — probe 21.3) |
| Rich Text, Description, Comments | field metadata | `MEMO ∧ active ∧ visibleInWebUI` — **done** |
| Risk Analysis | field metadata | `active ∧ ¬visibleInWebUI` — **done** |
| Attachments | `relations` → `Requirement Attachments` | `…/{id}/attachments` |
| Linked Defects | `relations` → `Linked Defects` | `defect-links` |
| Requirement Traceability | `relations` → `Traced From/To Requirements` | `req-traces` |
| Test Coverage | `relations` → `Test Coverage` | `requirement-coverages` |
| Business Models Linkage | `relations` → `Business Models Linkage` | `bpm-link` |
| History | **not** in `relations` | `…/{id}/audits` |

Rules for the implementation:

- **Enumerate from `relations`, do not hardcode the list.** The set differs per entity (requirement
  22, test 27, defect 17) and per project. A static list would be wrong on the first project that
  differs, which is the same mistake ADR 0005 exists to prevent.
- ⚠️ **`UI_HIERARCHY` / `UI_LINKED_ENTITIES` are not a filter.** They are the only two feature names
  observed and both appear on every relation returned, so they cannot be used to decide which
  relations become tabs. The `Label` is the signal.
- **History is a separate read and its coverage is known-partial** (`api-ref §9`) — the tab must say
  so rather than implying a complete audit trail.
- **A tab that cannot be filled is not shown.** Business Models Linkage in particular may have no
  usable REST read (probe 21 found no primary documentation for it); if a read fails, the tab
  reports why rather than rendering empty.
- Read-only in P1. These are editable relationships in ALM; adding/removing links is P2.

### Added to P1/P5 scope 2026-08-17 — rich text must actually render as rich text (user request)

**Requirement**: memo / MLT fields must display as formatted content — **bold, italic, underline,
bullet and numbered lists, tables, and embedded images** — not as the flattened plain text Alt-ALM
renders today.

This is currently an explicit limitation: `DetailPane` runs every memo body through
`htmlToPlainText` and shows the result, because memo fields hold a full `<html><body>` document and
rendering it is a security decision, not a formatting one.

- **The blocker is sanitisation, and it is real.** ALM stores raw HTML, and the deployment's own
  allowed-tag set lives in a server-side `sanitizer-whitelist.xml` that varies per install
  (`CLAUDE.md`, `api-ref §7`). Rendering that HTML in our page means trusting content authored by
  other users of the ALM instance. **`dangerouslySetInnerHTML` over raw ALM memo content is not
  acceptable** — it is stored-XSS by construction.
- **Required approach**: sanitise client-side against our own allowlist before rendering, and derive
  that allowlist from the formatting we actually intend to support rather than from what the server
  happens to permit. Two independent gates, not one.
- **Embedded images** are the sharp edge: probe-verified `<img src>` forms are an absolute REST URL
  or a `data:` URI (`api-ref §6.6`), and a REST URL means the browser fetches an authenticated
  resource — so images must be proxied through the BFF, not linked directly, or they will 401 in the
  page while working fine in curl.
- **Read side is P1-adjacent, write side stays P5.** Displaying formatted content and *authoring* it
  are separable; the editor, the canonicalised round-trip comparator and the upload flows remain P5
  as specified above. This entry raises the display half from "plain text forever" to a tracked
  requirement.
- **Until it is built, the plain-text rendering must be visibly labelled as such in the UI**, so no
  one mistakes a stripped document for an empty one.

**Also noted from the same reference screenshots, NOT in scope**: ALM's per-column filter row under
the grid header, the icon-only status columns (attachment / alarm / flag), and the bottom-docked
detail panel position. Recorded so they are decisions rather than oversights.

---

## P2 — Write core

**Objective**: the single write-safety client component (D7) fully wired to live writes; CRUD for
requirements/tests/design-steps/defects; coverage, traceability, defect-links; the BFF validation
layer that substitutes for bypassed workflow scripts.

**In scope** (`matrix` rows): requirement create/delete/rename #1–#3; requirement traceability #12;
add-to-coverage #15/#16; **Risk Assessment `rbt-*` field writes and Testing Level/Time computation
#17–#19** (Analyze/Analyze and Apply to Children moved here 2026-08-13 — see below, retracted from
`NO` by `live-probe-log.md` Probe 12); test/design-step create #33, #36, #39; **test-parameter
definition and step-parameter value recording #45** (moved here 2026-08-13 — see below, this was
previously believed REST-unreachable and deferred to OTA/P6, retracted by `live-probe-log.md` Probe 9);
defect create/detail/delete #96, #99, #103; defect-links #122; **bulk update #106 — RESCOPED, see
below**; basic non-embedded-image attachments #25, #180–185; filter-state persistence #154–156, #158.

**Out of scope**: Test Lab/runs, releases/cycles/milestones (P3), generator, rich-text editor UI and
embedded images (P5 — memo fields are writable here as plain/pre-canonicalized HTML only, no editor
UX).

**Key technical tasks**:
- Write-safety component, fully wired: fixed deterministic field order (`name` → relational ids →
  type/subtype last, `api-ref §3.2` — wrong order produces opaque NPE-style 500s); 5xx = "verify by
  query, never assume failure" retry discipline (`api-ref §3.3` — one 500 silently committed a row in
  probing); secret masking in all logs.
- ⚠️ **Bulk update #106, rescoped by probe 29: there is no bulk write endpoint on this deployment.**
  A multi-entity JSON body is parsed as **one** entity and 500s on the missing top-level `Fields`;
  the XML `<Entities>` wrapper is refused **400**, while the *same builder's* single `<Entity>`
  commits **201**. The previously planned "bulk 409 per-item result parsing (`api-ref §4.5`)" has
  **nothing to parse** — that section describes an API this server does not expose to us.
  So #106 is a **client-side loop over single-entity writes**, and that changes its risk profile
  rather than merely its implementation:
  - a partial failure is now **ours to report**, not the server's — N independent outcomes, each of
    which can be the 5xx-that-committed case (`api-ref §3.3`), so the loop must verify-by-query per
    row and present a per-row result, never a single "bulk failed";
  - there is **no transaction**. Half-applied is a normal outcome, not an error path, and the UI must
    say which rows changed rather than offering an undo that cannot exist;
  - do **not** expose a batch endpoint from the BFF that implies atomicity it cannot deliver.
  ⚠️ Re-verify on another instance before assuming this is a product limitation rather than a
  deployment one (open item 13).
  ✅ **Built 2026-12-01** as exactly that: `spa/src/grid/BulkUpdate.tsx`, a sequential loop over the
  existing single-record `PUT`, no BFF endpoint. Each row's grid value is its own stale-write baseline;
  per-row results in words; an UNKNOWN row is never retried; "Stop after this record" ends between
  rows and the summary counts the rows never attempted. Not offered inside a drill-in scope.
- ✅ **DONE (2026-08-19) — `AlmWriteValidator`.** BFF validation layer from runtime metadata; REST
  writes bypass workflow-script validation by default (`CLIENT_TYPES_BYPASS_REST_WF`,
  `api-ref §6.8`), so the BFF independently enforces what the stock client's scripts would have (D4).
  ⚠️ **Scoped down from this line's original wording, deliberately.** It enforces unknown/virtual/
  server-owned fields, date and datetime grammar, declared string size, and the memo-is-HTML trap —
  but **NOT `Required`, NOT `Editable`, and NOT `List` bindings**:
  - `Required`/`Editable` are unreliable (probe 9: `test-parameter.ref-count` is `required:false,
    editable:false` and the create fails without it). Enforcing either refuses writes ALM accepts.
  - `List` membership needs a lookup-list client that does not exist yet; every Y/N flag is a
    LookupList, so a wrong guess rejects correct writes. Deferred, and passed through meanwhile.
  - Numbers accept decimals: integer-ness is **UNVERIFIED**.
- ✅ **DONE (2026-08-19) — `RecordController` / `RecordService`**, `POST/PUT/DELETE
  /api/records/{collection}` plus a separate `POST .../{id}/comments` route, 10 live contract cases.
  ⚠️ `runs` and `attachments` are **excluded by design** — `POST runs` fails definitively, and an
  attachment is multipart rather than a JSON entity. CRUD endpoints: `POST/PUT/DELETE requirements`, `tests`, `design-steps`, `defects`
  (`api-ref §6.1/§6.4/§6.5`); `requirement-coverages` (auto-creates one `test-config-coverages` row
  per link — never POST that side table directly, `api-ref §6.2`); `req-traces` (`api-ref §6.3`);
  `defect-links` (`second-endpoint-type` confirmed only for `defect`/`requirement` — do not assume
  other target types work, `api-ref §6.5`).
- ✅ **DONE (2026-08-21) — linking (#12, #15, #16, #122).** `LinkService` +
  `POST /api/records/{collection}/{id}/links/{tabKey}/{tableKey}`, `LinkPicker` and a per-row unlink
  in the SPA. ⚠️ **The create body is derived from relation metadata, not hardcoded per entity** —
  see `SESSION-STATE.md` for the three traps in that derivation, and probes 38/39 for the live
  verification. `requirement-coverages` still auto-creates one `test-config-coverage` row, and probe
  38 confirms deleting the coverage removes it, so unlinking leaves no orphan.
- ✅ *Done 2026-11-26 (probe 40), built as a hand-built multipart body with the file part last — the
  octet-stream+`Slug` route was not used.* Attachments: octet-stream+`Slug` upload (`ref-subtype=0` only) and a basic multipart client
  (full `ref-subtype=1` embed flow deferred to P5, but multipart must be integration-tested against
  the real server now per D2's named risk).
- Risk-Based Testing (RBT) matrix (`matrix #17–#19`, `live-probe-log.md` Probe 12 §12.1): Testing
  Level/Time computation ("Analyze"/"Analyze and Apply to Children") is a client-side lookup over the
  already-REST-writable `rbt-*` fields (`api-ref §8`) — `TestingPolicyMatrix`, `RiskCalculationMatrix`,
  `TestingLevelPercentage`, `TestingEffortForFCLevel` are the lookup tables. **The tables themselves
  need a one-time OTA read per project** (`TDConnection.Customization.RBT`) — since they are per-project
  admin config that rarely changes, capture them manually (or via the OTA sidecar once it exists in P6)
  rather than making this feature depend on the sidecar being deployed at runtime. **Never hardcode the
  captured values** — they are project-specific (this sandbox's own `TestingPolicyMatrix` happens to be
  risk-only, ignoring functional complexity, which will not generalize to another project).
- Test-parameter/step-parameter CRUD (`api-ref §6.4`, `live-probe-log.md` Probe 9): `POST
  tests/{testId}/test-parameters` to **define** a parameter (`name` + `ref-count` — `parent-id` comes
  from the URL, read-only in the body); `POST step-parameters` to **record a value**, with
  `parent-id` = the **`test-parameter`'s** id, not the test/design-step id (this was the shape bug
  behind the original "no REST path" finding); `PUT test-parameters/{id}` with `default-value` to set
  a default. **Write hazard**: `ref-count` is metadata `editable:false, required:false` but 500s as
  `"missing required field TP_REF_COUNT"` if omitted on create — always send it (`api-ref §3.6`, a
  second instance of the field-order hazard's class of trap). No OTA dependency for any of this.

**Dependencies**: P1 (metadata, query builder, tree UI to navigate to records).

**Exit criteria**: create/edit/delete flows work end-to-end against the sandbox for requirements,
tests, design-steps, defects; write-safety unit tests cover the field-order regression and a mocked
"500 that committed" case; ~~BFF validation layer rejects a write missing a metadata-Required field
before it reaches ALM~~.

⚠️ **That last criterion is WITHDRAWN (2026-08-19), and was wrong when written.** Probe 9 (2026-08-13)
established that metadata's `Required` flag does not mean "required on create" — the field that
actually broke a create was reported `required:false, editable:false`. A validator built to this
criterion would **refuse writes ALM accepts** while still failing to prevent the create that
motivated it. It is replaced by: *the validation layer rejects a write against fields this project
does not have, and does not reject one for a flag probing showed to be unreliable* — an absence now
pinned by tests in `AlmWriteValidatorTest.DeliberateOmissions`.

**Also met**: an unresolved `UNKNOWN` write is surfaced to the caller as `UNKNOWN` with a follow-up
verification attempted, never flattened to success or failure.

**Sandbox contract-test gate**: full gate active — every contract-test write uses `ALTALM-*` prefix,
cleanup in `finally`, orphan sweep asserts zero survivors post-suite.

**Deferred probe executed at phase start**: ✅ **DONE — probe 30, 2026-08-18**, and it changed the
task from a formatting decision into a data-loss defence:

- ⚠️ **A PUT REPLACES the memo.** There is no server-side append. The obvious comment UI — a box, a
  button, PUT the new text — **silently deletes the record's entire comment history**, including
  comments other people wrote in the stock client, and answers HTTP 200. Comment writes must be
  **read-modify-write in the BFF** (one enforcement point, D7), never in the SPA.
- That inherits the **lost-update** problem: two people commenting at once, last writer wins,
  silently. ✅ *Settled: it is **not** one (probe 31 — a stale `ver-stamp` is accepted), and the stale-write guard
compares field values instead (probe 34, `AlmStaleWriteGuard`).* `ver-stamp` increments on write; whether it works as an optimistic-concurrency token is
  **UNVERIFIED** and P2 must settle it before the comment UX ships.
- ⚠️ **The field name differs per entity and does not track the physical name**: requirement
  `comments` (`RQ_DEV_COMMENTS`), defect `dev-comments` (`BG_DEV_COMMENTS`), test `dev-comments`
  (`TS_DEV_COMMENTS`), run `comments` (`RN_COMMENTS`). Discover from metadata; a constant that is
  right for a defect is wrong for a requirement.
- **The server adds nothing** — no banner, no user, no timestamp (workflow bypass). The whole
  convention is ours.
- ⚠️ **The stock client's exact banner format is UNVERIFIED and cannot be probed**: it needs one
  comment written through ALM's own UI, and the projects that had them are no longer reachable.
  Isolate the format behind **one function** so correcting it later is a one-line change.

---

## P3 — Test Lab + planning

**Objective**: test-set tree, test instances, the Fast_Run execution flow, run-steps UI; releases,
cycles, milestones.

**In scope** (`matrix` rows): test-set/folder create #60, #62 (partial); test-instance create #68,
#69, #70; manual-run execution via Fast_Run synthesis #72, #87, #88, #89; run continuation #74, #90;
run-details composite flows #91, #92, #93 (partial); execution grid #79, #85, #94, #95; releases
#140; cycles #141; milestones #142; Master Plan client-side timeline #144.

**Out of scope**: BPT/Business Components (OTA, `matrix #54–57` — P6), automatic runner/lab
infrastructure (`matrix #75`, out of practical REST-only reach), timeslots (`matrix #81` — OTA, P6),
scope items/KPIs (`matrix #143/#145` — NO, absent from REST). *(Test-parameter/step-parameter value
recording, previously listed here as an OTA-gated gap, moved to P2 — retracted by `live-probe-log.md`
Probe 9, see P2.)*

**Key technical tasks**:
- Test-set binding chain: `test-set-folders`→`test-sets`(`subtype-id=hp.qc.test-set.default`)→
  `test-instances` — **legacy naming trap**: `cycle-id` on a test-instance means *test-set* id, not a
  release cycle (`data-model §2.7`). Use an explicit named field mapping in code, not a literal
  `cycle-id` variable, to keep the trap from propagating into the UI/generator.
- Run creation: **direct `POST runs` fails definitively (8/8 probe attempts)** — the only confirmed
  path is `PUT test-instances/{id}.status`, server-synthesizing a `Fast_Run_<...>` run with
  auto-copied run-steps (`data-model §2.9`, `probe log` Probe 6). Run name is server-generated,
  non-overridable — no "name this run" field. Run-steps do not auto-aggregate status to/from the
  parent run (verified absent in one directional case only — not an exhaustive matrix).
- Releases/cycles/milestones CRUD: cycle dates are **server-enforced** inside the parent release's
  window (`api-ref §6.7`) — pre-validate client-side for an inline error instead of a raw 500.
  Milestones parent under a **release** (`MS_RELEASE_ID`), not a folder (`data-model §2.8`).

**Dependencies**: P2 (write-safety component, test/design-step CRUD to have something to instance).

**Exit criteria**: full manual-run flow (create test-set → instance → Fast_Run via status PUT → verify
run-steps auto-copied) succeeds reliably against the sandbox; release/cycle/milestone CRUD works with
client-side date pre-validation; deferred probes below are resolved or the phase explicitly documents
the fallback taken if not.

**Sandbox contract-test gate**: full gate; note that Fast_Run names are server-generated (not
`ALTALM-*`-prefixable directly) — cleanup/orphan-sweep for this phase must additionally sweep runs by
parent test-instance/test-set ancestry, not by name pattern alone.

**Deferred probes executed at phase start**: release-folder root id (`live-probe-log.md` §Open items
#10 — ✅ *answered: id 1 "Releases", found via `{parent-id[-1]}` (probe 15) — still discover it, never
hardcode.* `data-model §2.1` flagged this UNVERIFIED; probe `release-folders?query={parent-id[0]}` before any
hardcoded release-folder creation); test-set→release/cycle assignment field (`matrix #61`).

---

## P4 — Generator MVP

⚠️ **Split on 2026-11-26** (see "Status and replan" at the top):
- **P4a — now, over the existing write path:** release → cycle → milestone; requirement hierarchy
  (types resolved from metadata, never hardcoded ids) + req-traces; test folders → tests → design
  steps → test parameters → step parameters; defects; links (requirement coverage, and defect-links to
  requirement/test/test-set/test-config — probe 38). Runs inside the BFF on `AlmWriteClient`, so every
  write gets ordered serialization, 5xx verify-by-query and `AlmKnownRefusals`. **One record per
  request** — there is no bulk endpoint (probe 29) — sequential within a DAG level, each 5xx settled
  before a dependent write. Dry-run by default; its own allowlist, separate from enrolment.
- **P4b — after P3:** test sets → test instances → Fast_Run runs.

The rest of this section describes P4 as one phase; its P3 dependency applies to P4b only.

**Objective**: the DAG-ordered generator engine (D6) — dry-run by default, allowlist-gated writes,
seedable, with provenance marking and cleanup; user seeding so `UsersList` fields don't degenerate.

**In scope**: the full verified creation-order DAG (`data-model §2.11`, feasibility-matrix
"Generator-impact appendix"): release/cycle/milestone → requirement (+ traces) → test → design-step
(plain text only, no `<<<param>>>` tokens yet — P5) → **test-parameter (Route A direct create) →
step-parameter (value record)** → test-set/instance → Fast_Run → defect + links. Test-parameter/
step-parameter generation moved here (was believed OTA-gated; retracted by `live-probe-log.md` Probe 9
— `data-generator-spec.md` §4/§9); Route A (`POST tests/{testId}/test-parameters`) is preferred over
token-authoring because it is deterministic and does not depend on rich-text/sanitizer machinery,
which is why it belongs in the DAG engine itself rather than waiting on P5. Field-type→strategy matrix
for the 8 types (`api-ref §8`); Required/Editable/System=read-only respect (191 of 432 probed fields
are non-negotiable read-only — `api-ref §8`); the two genuinely multivalue fields
(`requirement.target-rel`/`target-rcyc`) handled per whatever the P3 deferred probe resolved, or left
unimplemented with an explicit `UNVERIFIED` flag if unresolved. User seeding via SA API
(`POST site-users` + `POST .../projects/{p}/users`, Customer Admin role verified — `api-ref §6.9`).

**Out of scope**: rich-text/memo content generation and embedded images (P5); the `<<<param>>>`
entity-encoded step-text token (Route B, cosmetic UI-authenticity marker) is deferred to P5 alongside
the rest of rich-text authoring — but this no longer blocks parameter *data* generation, which uses
Route A above and needs no rich-text infrastructure.

**Key technical tasks**:
- DAG engine executing the creation order above via P2/P3's write-safety-wrapped CRUD; refuses to run
  against any domain/project off the explicit allowlist (D6, `CLAUDE.md`); dry-run is default and
  must produce a deterministic plan issuing no write.
- Seedable PRNG: identical seed → byte-identical dry-run plan (test-strategy.md reproducibility test).
- Provenance: configurable name prefix, default `ALTALM-GEN-<runid>`, stamped on every generated
  record; cleanup sweeps strictly by this prefix query and refuses to delete non-prefixed records (D6).
- Coverage generation must not double-write — one `requirement-coverage` POST auto-creates the
  config-coverage row (`api-ref §6.2`); treat as a side effect, not a separate DAG node.
- Run generation goes through the P3 Fast_Run route exclusively — never attempts direct `POST runs`.

**Dependencies**: P2 (write-safety, entity CRUD) for P4a; P3 (test-lab chain, Fast_Run route) for P4b only.

**Exit criteria**: seed reproducibility test passes; dry-run golden-file test passes; allowlist
refusal test passes (attempted write against a non-allowlisted project/domain is refused, zero calls
made); a full happy-path DAG run against the sandbox creates a realistic interlinked dataset end-to-end
and the generator's own cleanup feature, run afterwards, removes exactly the records it created (a
product feature under test, not the retired probe-cleanup rule).

**Sandbox contract-test gate**: generator-specific prefix (`ALTALM-GEN-<runid>` rather than bare
`ALTALM-*`); assertions on the snapshot delta, per the corrected gate at the top of this document.

---

## P5 — Rich content

**Objective**: rich-text editor with sanitizer-aware round-trip, embedded images, attachments UI;
extend the generator with rich-text/image content strategies.

**In scope** (`matrix` rows): rich-text description/comments editing #26, #191; attachment types/upload/download #180–190, including the full embedded-image flow; row #45's **Route B only** — parameter-token authoring, the entity-encoded `<<<name>>>` step-text marker (must be HTML-entity-pre-encoded — `&lt;&lt;&lt;name&gt;&gt;&gt;` — or the sanitizer mangles it to `<<>>`, `data-model §6`) — for UI-authenticity; the parameter *object* itself (definition, default value, step-value recording) is P2/P4 work, not gated on this phase.

**Out of scope**: *(nothing parameter-related remains out of scope here — `step-parameters` value
recording moved to P2, retracted from "REST-unreachable" by `live-probe-log.md` Probe 9.)*

**Key technical tasks**:
- Canonicalized-HTML comparator: memo storage is a full `<html><body>` document, not byte-identical
  on round-trip — `<script>` stripped, implicit `<tbody>` inserted, whitespace re-pretty-printed
  (`api-ref §7`). Round-trip tests canonicalize before comparing, never compare raw bytes.
- Rich-text editor writes HTML-entity-encode any literal `<`/`>` in free text not itself constructed
  as valid markup (general mitigation, not just parameter tokens — `data-model §6`).
- Embedded images: two confirmed working paths — (1) octet-stream+`Slug` upload (`ref-subtype=0`) +
  `<img src>` as a **full absolute REST URL** or `data:` URI (bare filename/relative path silently
  strips `src` — never generate those, `api-ref §6.6`); (2) hand-built multipart upload with
  `ref-subtype=1` (works, but is a client-library compatibility risk — integration-test per stack,
  `api-ref §6.6`, D2).
- Generator: rich-text block grammar, image-embed strategy using the same two paths, entity-encoding
  of any generated `<<<param>>>`-shaped free text.

**Dependencies**: P2 (write path for memo fields), P4 (generator engine to extend).

**Exit criteria**: canonicalized round-trip test passes for a torture-HTML block; embedded-image
end-to-end test passes (upload → PUT memo with `<img src>` → GET → image renders) for both confirmed
upload paths; generator-produced rich-text content survives the sanitizer without token mangling.

**Sandbox contract-test gate**: full gate.

**Deferred probe executed at phase start**: `IMAGE_COMPRESSION_LEVEL` round-trip (`live-probe-log.md`
§Open items #10 — new in 25.1, untested whether the server re-encodes uploaded image bytes) — probe
before finalizing the generator's image-strategy byte-comparison tests.

---

## P6 — Optional + hardening

**Objective**: the OTA bridge sidecar (D3); version-control (check-in/out) support; favorites; the
audits/history view (with its partial-coverage caveat made explicit in the UI); remaining
deferred-probe follow-ups.

**In scope** (`matrix` rows): baselines #23, #148–151 (OTA); Business Components/BPT #42, #54–57
(OTA, license-gated — `GET /components` 403, `GET /business-components` 404, `data-model §6.7b`);
pinned test sets #63/#64 (OTA); purge runs #66 (OTA — per-id delete already works as a REST substitute
per-item); automatic runner infra #75 (out of reach without lab hosts); timeslots #81 (OTA); similar
defects #108 (OTA); alerts/follow-up flags #109/#110/#166/#195–197 (OTA — #166 aligned with its
siblings 2026-08-13, `live-probe-log.md` Probe 12 §12.2); favorites #117/#160 (PARTIAL, full
CRUD/permissions to confirm); libraries #147/#153 (OTA); Business View graphs #129 (OTA — added
2026-08-13, Probe 12; `Customization.BusinessViews`/`GraphBuilder`, read-verified only); Scorecard/KPI
#145 (OTA — added 2026-08-13, Probe 12; `Customization.KPITypes`/`KPIFactory`, read-verified only);
Report template authoring/execution #132/#133 (OTA — added 2026-08-13, Probe 12;
`Customization.ReportProjectTemplates`, read-verified only; authoring *new raw SQL* stays out of scope
by hard constraint regardless); data-hiding per group per module #205 (OTA — added 2026-08-13,
Probe 12; `Customization.Modules`/`Permissions`/`UsersGroups`, read-verified only, per-module accessor
arity still open — `risks-and-open-questions.md` Q37); history/audit views #173/#176 (PARTIAL —
UI must state the partial-coverage caveat, not imply full history); versions/VC UI #174/#177
(PARTIAL — check-out/in write sequence unprobed until this phase). *(Step-parameters via OTA
[`StepFactory`] removed from this list 2026-08-13 — retracted by `live-probe-log.md` Probe 9, which
closed parameter definition and values over documented REST; see P2. Analyze/Analyze and Apply to
Children [`matrix #18`] does NOT belong in this phase either — it needs only a one-time OTA capture of
the RBT matrix, not a live sidecar dependency, and its client-side computation lands in P2; see P2's
Key technical tasks. ADR 0003's OTA justification now rests on eight named surfaces, not two — see
ADR 0003 Addendum 3 for the full current scope and the read-vs-write distinction.)*

⚠️ **Five of the newly-added rows above (#129, #132/#133, #145, #166/#109/#196/#197, #205) are
confirmed read-reachable only** — Probe 12 was a read-only pass that verified the underlying COM
objects exist and documented Add/Remove/Delete methods are present, but never called one. Write
capability is `UNVERIFIED` for all of them (`risks-and-open-questions.md` Q39); a dedicated write probe
against each is a prerequisite before this phase implements anything beyond a read-only view for them.

**Out of scope**: anything requiring a REST surface this project has confirmed absent, with no OTA
path either (text search/global search #107/#119/#170/#214, risk export to Word #20, Live Analysis
#83/#134 — all `NO` verdicts reconfirmed 2026-08-13, Probes 11–12, `_raw/no-verdict-recheck.md`).
**Business-view graphs, Scorecard/KPI, and report authoring are no longer out of scope** — corrected
2026-08-13; they were reclassified `NO`→`OTA` by Probe 12 and are listed in-scope above.

**Key technical tasks**:
- OTA bridge sidecar (D3): small internal HTTP API for REST-unreachable operations. Scope narrowed
  from three to two named gaps on 2026-08-13 (step-parameters definition dropped, closed over REST by
  `live-probe-log.md` Probe 9: BPT components if license allows, similar-defects) — then **grew to
  eight named surfaces the same day** (Probes 11–12 NO-verdict recheck: RBT/Testing-Policy matrix
  one-time read for #18, KPI types, report templates, business views, alerts, permissions/data-hiding —
  see ADR 0003 Addendum 3 for the full current scope). The sidecar is now load-bearing for the
  product's feature surface, though still off the generator's critical path. **Settle the
  implementation-language decision (.NET vs Python + `pywin32`) at this phase's kickoff, before writing
  sidecar code** — ADR 0003 Addendum 3 argues the eight-surface scope makes this worth resolving early
  rather than deferring further; .NET scored 5/5 on COM interop in ADR 0002 against Python's 3/5.
  Implementation language decided when `tdconnect.exe` is supplied (candidates: .NET COM interop, or
  Python + pywin32 — see architecture.md's ADR). BFF treats the bridge as optional: absent bridge →
  features degrade behind capability flags; mainline works fully without it.
- Version-control UI: `.../{id}/lock` and `.../{id}/versions` sub-resources exist and are readable;
  check-out/check-in/undo-check-out write sequence and two-version compare are probed and implemented
  here for the first time (`api-ref §5`, restricted to requirements/tests/resources).
- Audits/history view: `GET .../{id}/audits` exists on 24 entity types but coverage is confirmed
  incomplete (status-field changes only; creates and memo PUTs invisible — `probe log` Probe 4 §10).
  UI carries this caveat visibly, not presented as a complete history.
- Mail: capture the stock web client's `POST .../{id}/mail` body shape (4/4 attempted shapes failed —
  `api-ref §9`) if pursued; otherwise Alt-ALM sends its own mail (fallback plan, `matrix #198`).

**Dependencies**: all prior phases; OTA bridge work specifically depends on the user supplying
`tdconnect.exe` (blocking precondition — the phase's OTA-dependent tasks are gated behind that, not
the phase as a whole).

**Exit criteria**: OTA bridge capability flag correctly reports absent/present and features degrade
gracefully when absent; VC check-in/check-out flow works against the sandbox; favorites full CRUD
confirmed; audits view ships with the partial-coverage caveat visible in the UI copy itself.

**Sandbox contract-test gate**: full gate for all REST-reachable work in this phase; OTA-bridge
operations are tested separately (COM/Windows-only, not a sandbox REST contract test) once the bridge
exists.

**Deferred probes executed at phase start**: mail body shape (`live-probe-log.md` §Open items #10);
audit coverage isolation — plain-field PUT vs. memo PUT (`live-probe-log.md` §Open items #10); versions
check-in/check-out write probe (`live-probe-log.md` §Open items #10). *(The "step-parameters via OTA"
deferred probe formerly listed here is retracted — resolved directly over REST by Probe 9, no OTA
probe needed; see P2. A new, unrelated open item from Probe 9 — why `DELETE design-steps/{id}` 500s
when a `step-parameter` still references it — is tracked as Q35 in `risks-and-open-questions.md`,
scoped to P4/P5 generator cleanup-path work, not this phase.)*

---

## P7 — Landing page, warm frosted-glass design, key rotation, Libraries (user, 2026-12-03)

Agreed with the user on 2026-12-03, in this order unless they reorder it. Each item is its own branch and PR.

### P7a — Warm frosted-glass design system
🔁 **Re-coloured 2026-12-04: slate + indigo** (user: "i dont like the pink theme"; picked from cool-blue / grey-teal /
slate-indigo / warm-without-pink). Same glass roles; only the scheme ingredients changed. Every text token >= 5.0:1 on
its worst ground in both schemes, glass over the strongest glow included; series palette re-validated unchanged.
✅ **BUILT 2026-12-04** (branch `p7/glass-design`). What shipped, where it differs from the plan below:
- Warm palette on every token, both schemes; contrast computed for every text token on every surface **and** on each
  glass role flattened over the most saturated point of the wash (muted text >= 5.0:1 light, >= 4.7:1 dark). The chart
  series palette passed the dataviz validator unchanged on both warm surfaces. Accent is terracotta; danger moved to a
  crimson so "selected" and "failed" never share a hue. Two latent bugs fixed on the way: `RecordEditor.css` used
  undefined `--ok`/`--warn`/`--text-dim` (literal fallbacks in every theme), and the delete button put literal white
  text on the dark scheme's light danger fill (~2:1) - now `--on-fill`.
- Glass is **roles, not per-component recipes**: `--glass-chrome/-side/-pane/-pop`, `--pane-surface(-alt)`,
  `--glass-border/-shine/-filter`, `--backdrop`, `--pane-gap/-radius/-rule/-ring`. Solid mode redefines only the roles,
  from four places (`data-glass="off"`, `prefers-reduced-transparency`, no `backdrop-filter` support, forced colours/print).
  Inside the detail pane the surface tokens are redefined to their translucent versions, so no rule in DetailPane.css
  changed.
- ⚠️ **Flush glass is invisible** (first attempt): a pane over a smooth wash shows nothing to blur. In glass mode the
  rail, grid and detail pane FLOAT - 8px gutter, 12px radius, lit ring; solid mode zeroes those and is the old flush
  layout exactly. Panels (Analysis/Dashboard/BPM) are a glass sidebar plus a solid content card; the generator is one card.
- ⚠️ **Popovers are 92% opaque, not ~80%**: they float over text, and a browser can report `backdrop-filter` support yet
  not blur - Firefox's screenshots in this profile drew no blur even for a bare test div (UNVERIFIED whether the live
  window does). A popover must be legible unblurred.
- Header **Glass / Solid** switch next to the theme switch (`alt-alm.surface`), disabled with a reason when the OS asks
  for reduced transparency or the browser cannot blur. Densities are untouched (row height only).
- **Tokens first** (`index.css`): a warm palette (amber/terracotta accents over warm neutrals), glass surfaces
  (`--glass-bg`, `--glass-border`, `--glass-highlight`, `--glass-blur`, `--glass-shadow`), light and dark both, all
  three densities. A subtle warm gradient backdrop behind the panes - frosted glass needs something behind it to blur.
- **Glass where it reads**: top bar, module rail, detail/preview pane, menus, popovers, dialogs, tooltips/InfoTips.
  Grids, charts and the BPM diagram stay solid (legibility; blur behind scrolling tables is costly).
- **Safeguards**: contrast checked against the worst case behind each pane (WCAG AA); `@supports not
  (backdrop-filter)` and `prefers-reduced-transparency` fall back to solid; a header **Glass / Solid** switch next to the
  theme switch, persisted per viewer. Re-validate the chart series palette on the new surfaces (dataviz validator).
- **Sweep**: every component off hard-coded backgrounds onto the tokens; Firefox screenshots in light/dark x 3 densities.

### P7b — My Homepage: integration and migration landing page (all six)
🟡 **Slice 1 BUILT 2026-12-04: the homepage panel + (1) Project census** - every enrolled project x 13 collections,
live (`GET /api/home/census?project=`, one `page-size=1` read per collection, probe 69), Export JSON, and **Compare
with a file** (signed change per cell; a project missing from the file is said so). A collection that cannot be read
shows "not read", never 0. Rail: My Homepage BUILDABLE -> READABLE panel. Next slices: (2)+(3) changes since T and the
feed (⚠️ req-traces have no `last-modified`, probe 69), (4) schema drift, (5) data quality, (6) health + generator.
🟡 **Slice 2 BUILT 2026-12-04: (2) Changes since a check + (3) Recent changes** for the header's project.
`GET /api/home/marker` (per collection: newest `last-modified`, the ids at that second, every id - ALM's clock, ids
only), `GET /api/home/changes?collection&since` (`last-modified >= since`, newest first, capped 500), `GET
/api/home/recent?limit` (newest per collection, dated rows only). The SPA keeps the marker in localStorage and diffs:
added/deleted from ids, changed from the since-query minus the marked second's own rows. Traces say "not tracked".
Verified live end to end (probe 69 continued). No time zone is assumed: ALM here runs UTC-8.
🟡 **Slice 3 BUILT 2026-12-04: (4) Schema drift.** `GET /api/home/schema?project&fresh` = one project's metadata
snapshot (11 entities: fields with label/type/required/size/list-by-NAME/multi-value/references/UDF, subtypes, all lookup
lists with values; `fresh` invalidates the no-expiry cache). The SPA diffs A against B, where B is another enrolled
project or an exported schema file (another ALM instance, or this project before a change). A part one side could not
read is a gap; a part neither side could read (six entities' subtypes, everywhere) is a quiet note.
🟡 **Slice 4 BUILT 2026-12-04: (5) Data quality.** `GET /api/home/quality?project` reads the ten main entity collections
plus the three link collections once (capped 20,000 rows each; bigger = reported unchecked, never half-checked) and
returns: **orphans** (driven by metadata - every Reference field naming a checked entity; link collections by their
probe-verified id fields; `0`/negative ids are sentinels unless such a row exists), **duplicate names** (same parent,
case/space-insensitive; runs and test-instances skipped), **empty required** (required, non-system, non-virtual). The
SPA card runs on demand only (it reads every record) and shows counts with up to 20 examples each.
🟢 **Slice 5 BUILT 2026-12-08 (#85): (6) Connection health.** `GET /api/home/health?project`: ALM answering for the
project (one `releases` read, status + time only), the session pool, ALM's bad answers in the last hour
(`AlmUpstreamErrors`, counts and times only), the Windows add-on's `/health`, and the five newest generator runs.
**All six homepage panels are now built**; the "one-click scenario" from item 6 is the generator panel itself.
1. **Project census** - per enrolled project: counts by entity (requirements, tests, test sets, instances, runs,
   defects), links, attachments, folders; export JSON. The before/after fingerprint of a migration.
2. **Changes since T** - **live query, no local copy of ALM data** (user's call, 2026-12-03): `last-modified[>=T]` per
   collection gives what was ADDED or CHANGED since a chosen time, with who and when. ⚠️ **Deletions are not
   readable over REST** (2026-12-03: `deleted-asset-infos` 403 for this key, `event-logs` 405 - the entity list names
   both), so "what was REMOVED" needs the id list at T: an optional, ids-only marker per collection (no field values),
   saved when the user starts a check. Field-level "what changed" comes from audits where ALM records them (partial).
   Server time vs viewer time must be handled explicitly.
3. **Recent changes feed** - the same query, last N minutes/hours, across modules: watch an integration write.
4. **Schema drift / field mapping** - two projects' fields, lists, required rules, UDFs and subtypes side by side.
5. **Data-quality checks** - orphans (instances without tests, coverage to missing records), duplicate names, empty
   required fields - before a migration.
6. **Connection health + generator** - ALM session pool, API key validity, OTA sidecar status, recent ALM 5xx; recent
   generator runs and a one-click scenario.

### P7c — Rotate the ALM API key from the portal
Today a rotation means editing `C:\AltALM\Secrets\ALM_API_credentials.json` on the server and restarting both tasks
(`docs/deploy.md`). Wanted: do it from Alt-ALM itself.
- `POST /api/admin/credentials` with the new client id + secret: **test-login first**, then write the file atomically,
  drain and rebuild the session pool, and have the sidecar reload (a reload route, or a restart of `AltALM-OTA`).
  The secret is never echoed back, logged or returned; the UI shows only "key ending ...xyz works".
- ⚠️ **There is no Alt-ALM login** (accepted, ADR 0004 Addendum 2), so anyone on the LAN could otherwise swap the key -
  re-pointing every write at another ALM user, or breaking the server. **Decision needed from the user**: how this one
  route is guarded - e.g. an admin passphrase whose hash is set once at deploy time, or localhost-only, or "must also
  present the current secret". Cross-site and DNS-rebinding refusals (`RequestOriginGuard`) apply as for every write.

### P7d — Libraries, built against the sandbox
Approved 2026-12-03: create a library (and a baseline) in the **sandbox** over OTA (`LibraryFactory`,
`BaselineFactory`; probe 68 found none in any project), `ALTALM-*` names, kept per the no-deletion rule; then a
read-only Libraries panel (libraries, their folders' contents, baselines, baseline comparison if OTA exposes it) via
the sidecar. Rail: NEEDS_SIDECAR -> READABLE panel.

## Deferred probes — summary map

From `live-probe-log.md` §Open items #10, mapped to the phase executing each (usually the start of
the phase that needs the answer):

| Deferred probe | Executed in |
|---|---|
| ~~`alm-web` dialect body shape~~ ✅ **DONE (probe 15)** | ~~P1~~ closed — Q2/R11 closed, R15 opened |
| ~~Comments-append banner convention~~ | Not probeable without a comment written in ALM's own UI; isolated behind one function (CLAUDE.md) |
| ~~Release-folder root id~~ ✅ **DONE (probe 15)** — id 1, discovered via `{parent-id[-1]}` | closed — Q6 |
| Duplicate-link 500 commits nothing? (Q49) | P4a — the first thing that writes links in volume |
| Test-set → release/cycle assignment field (`matrix #61`) | P3 |
| `IMAGE_COMPRESSION_LEVEL` round-trip | P5 (rich content) |
| Mail POST body shape | P6 (hardening) |
| ~~Step-parameters via OTA (`tdconnect.exe`-gated)~~ | **Retracted — resolved directly over REST, Probe 9. No OTA probe needed; see P2.** |
| Audit coverage isolation (plain-field vs. memo PUT) | P6 (audits view) |
| Versions check-in/check-out write probe | P6 (VC UI) |

---

## Milestone / sequencing view

```
P0 Foundations
  └─▶ P1 Read-only Alt-ALM
        └─▶ P2 Write core
              ├─▶ P3 Test Lab + planning
              │     └─▶ P4 Generator MVP
              │           └─▶ P5 Rich content  ◀── also depends on P2 directly
              └─▶ (P5 rich-text write path depends on P2's memo-field CRUD)
                    └─▶ P6 Optional + hardening  ◀── depends on all prior phases;
                                                      OTA-bridge tasks additionally
                                                      gated on tdconnect.exe supply
```

⚠️ **Superseded 2026-11-26** — the diagram above is the original plan. The current order is
D1 → P4a → P2 remainder → P3 → P4b → P5 → P6 (see "Status and replan" at the top).

Strictly ordered: P0 → P1 → P2. From P2, P3 and P5's editor-independent groundwork can proceed in
parallel, but P5's generator-integration needs P4, and P4 needs P3's Fast_Run route — so the practical
linear path is P0 → P1 → P2 → P3 → P4 → P5 → P6. P6 is the only phase also gated on an external
precondition (`tdconnect.exe`), not purely on earlier phases.
