# ALM Faker — Record Generator Specification

Elaborates lead-brief decisions **D6** (generator non-negotiables) and **D7** (write-safety
component) in `docs/plan/_lead-decision-brief.md` against the verified research corpus. Carries
forward CLAUDE.md's hard constraints: documented REST only, `Secrets/` never read into a document,
sandbox-only writes with an explicit allowlist, `UNVERIFIED` labelling discipline, and "never invent
API behaviour." Every API-behaviour claim below cites `alm-data-model.md` or `alm-api-reference.md`
by section; design defaults (distributions, prefixes, phrasing of refusal messages) are stated as
such and are not API facts.

> **Revised 2026-11-26 (plan review, `plan-review-2026-11-26.md`).** This spec was drafted before
> probes 15–41 and carried five wrong assumptions: a bulk write endpoint (there is none, probe 29), the
> `{parent-id[0]}` root rule (wrong for two trees, probe 15), only two defect-link types (five work,
> probe 38), per-list `used-lists/{id}/items` reads (one call returns all lists, 2026-08-20), and
> hardcoded requirement-type ids (forbidden by ADR 0005). Each corrected passage is marked
> "(corrected 2026-11-26)". Where this spec and `live-probe-log.md` disagree, the probe log wins.
>
> **Revised again 2026-11-30 (P4a build plan, slice S1).** Milestone dates, multi-value
> `target-rel`/`target-rcyc` (verified by probe 33), the step-parameter body (probe 9), verification
> as the caller's finder, AC13's `ref-count` clause, P4a's "pending probe" entities, provenance for
> design-steps/parameters, and the `<<<name>>>` token (deferred to P5). Marked "(corrected 2026-11-30)".

---

## 0. Phasing — P4a now, P4b after Test Lab (decided 2026-11-26)

The generator was gated behind P3 (Test Lab) as a whole, but only one branch of its DAG needs Test
Lab. It is split:

| Phase | Branches (§4) | Write path | When |
|---|---|---|---|
| **P4a** | release-folder → release → release-cycle / milestone *(pending probe 43)*; requirement tree + `req-trace`; test-folder → test → design-step / test-parameter / step-parameter *(pending probe 44)*; `requirement-coverage`; defect + `defect-link` (endpoint types `defect`, `requirement`, `test`, `test-set`, `test-config`) | the existing `AlmWriteClient` path the UI already uses. Every write is live-verified **except the two marked pending probe** *(corrected 2026-11-30)*: milestones and step-parameters were verified by hand-built PowerShell probes (5 and 9), never through `AlmEntityBody`'s field order, and neither is in the BFF's writable collections yet. Step-parameters were also only ever posted against a **token-registered** parameter, never against a Route-A-only one, which is the case every P4a row hits. The build plan runs probe 43 (milestones, slice S6) and probe 44 (step-parameters, slice S7) before any code writes them; if probe 44 fails, step-parameters move to P5 | **next**, after the 2026-11-26 doc pass and the Origin check on writes |
| **P4b** | test-set-folder → test-set → test-instance → Fast_Run `run` (+ auto-copied `run-step`), run pass/fail mix | needs P3's Test Lab writes and the Fast_Run component | after P3 |

P4a also gives the write path its first sustained-volume test, which nothing exercises today. In the
DAG below, P4b nodes are marked **[P4b]**. Note `defect-link` to `test-set` is P4a only when the
test-set already exists (a pre-existing one in the project, or after P4b) — P4a creates no test sets.

**Deployment context (user, 2026-11-26).** Alt-ALM runs on one Windows server on the office LAN with
**one shared API key** against a dev/qa/test ALM instance; there is no per-user ALM identity and no
Alt-ALM login. So every generator write is attributed in ALM to the single API user, and anyone on the
LAN who can open the generator panel can run it against any enrolled project. The safety model of §2
(dry-run default, explicit allowlist, provenance prefix) is therefore the generator's **only**
guard — keep it a hard gate, never a warning.

---

## 1. Purpose & product placement

ALM Faker is **not a standalone tool** — it is a module of Alt-ALM (D6), sharing the BFF's session
manager, write-safety component (D7), and metadata service (D5) rather than reimplementing any of
them. Two halves:

- **BFF-side generation engine**: plan resolver, seeded PRNG, field-strategy dispatch, DAG-ordered
  executor, checkpoint/manifest store. Runs inside the same Spring Boot process as the rest of the
  BFF (D2) and calls ALM exclusively through the D7 write-safety client — it has no private HTTP path
  to `/qcbin`.
- **SPA-side UI panel**: plan authoring form (counts/distributions), allowlist-gated "Run" action,
  dry-run preview, live progress against the checkpoint stream, and a "Clean up this run" button.

**Use cases**: (1) seeding integration-test fixtures for Alt-ALM's own read/write test suite and for
third-party integrations being tested against ALM; (2) populating demo/sandbox projects with
plausible, interlinked data for stakeholder walkthroughs; (3) load-shaped data for pagination/query
performance testing (large flat collections — defects, requirements — where only volume matters and
DAG depth can be shallow).

Non-goals for the MVP (see §9): BPT, mail, cross-project or cross-instance generation, anything
requiring OTA/COM unless the bridge (D3) is present and its capability flag is set. **Test-parameter
authoring (definition, default values, and per-step values) is now IN scope for the MVP** — retracted
2026-08-13 from this non-goals list: it was previously excluded because `step-parameters` had no
confirmed REST creation path; `live-probe-log.md` Probe 9 closed that gap over documented REST (see
§4/§9).

---

## 2. Safety model (normative)

This section uses MUST/SHOULD per RFC-2119-style convention, binding for every implementation of the
generator engine.

1. **Dry-run is the default mode.** The generator MUST NOT issue any non-`GET` request to ALM unless
   invoked with an explicit `--execute`/`live: true` flag (naming is implementation-detail; the
   *default absence of a flag* MUST mean dry-run). A dry-run invocation MUST still perform the read
   calls needed to resolve metadata and roots (§4), since those are non-destructive.
2. ⚠️ **SUPERSEDED 2026-12-22 (user: "remove the record generator restriction on projects completely").** The
   generator has no project list of its own: any project Alt-ALM may write is a target, and the operator's controls
   are the execute switch, the previewed digest and the row cap. The original rule, kept for its reasoning:
   **Explicit allowlist, not a live-project picker.** The generator MUST refuse to write to any
   `(domain, project)` pair not present in an operator-maintained allowlist (config file or DB table,
   outside `Secrets/`). Refusal MUST be a hard stop before any write call is constructed — not a
   warning the operator can click through. The allowlist check happens even in dry-run mode's plan
   validation step, so a plan against a non-allowlisted project is flagged before the user ever
   reaches the "execute" button.
3. **Refusal semantics.** A refused run MUST: emit a single, specific error identifying which check
   failed (allowlist / missing seed / plan-validation error), perform zero writes, and leave no
   partial checkpoint file behind (or mark the checkpoint `REFUSED` if one was already opened for
   planning). Refusal is not an exception bubbling up from a failed API call — it is a pre-flight gate.
4. **Provenance prefix.** Every created record whose entity type carries a user-facing textual field
   (`name` on requirement/test/test-folder/design-step/test-parameter/test-set/test-instance/defect/
   release/release-cycle/release-folder/milestone/resource; `key` is not applicable here — design-step
   and test-parameter added, corrected 2026-11-30; a test-parameter's name must also stay unique per
   test ignoring case, probe 41) MUST have that field prefixed with a configurable run marker,
   default `ALTALM-GEN-<runid>` (`<runid>` = an opaque generator-assigned
   run identifier, not the seed itself, so the same seed can be replayed under a fresh run marker for
   comparison). Default separator/format: `ALTALM-GEN-<runid>-<ENTITY>-<ordinal>`, e.g.
   `ALTALM-GEN-8f3a-REQ-014`.
5. **Entities with no textual field cannot carry the prefix directly** — `req-trace`,
   `requirement-coverage`, `test-config-coverage` (auto-created side effect, §2.11 data-model),
   `defect-link`, `step-parameter` (no `name` field — its fields are `parent-id`, `used-by-owner-type`,
   `used-by-owner-id`, `actual-value` plus server-owned ones, probe 9 fixture; its provenance rides on
   its prefixed test-parameter and owning design-step/test — corrected 2026-11-30), `run-step`, and
   `run` itself (its `name` is server-assigned on Fast_Run synthesis and **cannot be overridden**,
   `alm-data-model.md` §2.9/§6, `alm-api-reference.md` §6.7b — this is a verified, non-negotiable
   constraint, not a generator choice). For these, provenance is
   **transitive**: every foreign key on such a record MUST point only at records created in the same
   run (or, for `run`, at a provenance-prefixed `test-instance` under a provenance-prefixed
   `test-set`). This is spelled out fully in §4's DAG table.
6. **Two cleanup modes.**
   - **Manifest replay (default, precise).** Every run writes a checkpoint/manifest (§3) recording
     every created `(entity-type, id)` pair in creation order. Cleanup-by-manifest deletes exactly
     those ids, in **reverse** of that order (children before parents — e.g. `run-step` before `run`,
     `requirement-coverage` before `requirement`), and MUST stop and report on the first delete that
     returns a non-2xx *and* fails a verify-by-GET check that the row still exists (§8).
   - **Prefix sweep (fallback, best-effort orphan recovery)** — used when no manifest is available
     (lost checkpoint, manual invocation) or to catch cross-run orphans. Query
     `{name[ALTALM-GEN*]}` (or the configured prefix) against every named entity collection, delete in
     the reverse-dependency order of §4's DAG, then **cascade** to unnamed children by looking up their
     parent-id/first-endpoint-id against the just-deleted (or about-to-be-deleted) prefixed ids —
     e.g. delete `run-step` rows whose `parent-id` matches a prefix-swept `run`; delete `run` rows whose
     `testcycl-id` matches a prefix-swept `test-instance`; delete `requirement-coverage` rows whose
     `requirement-id` matches a prefix-swept `requirement`.
7. **The generator MUST refuse to delete non-prefixed records.** Both cleanup modes operate only on
   ids that are either (a) present in a manifest this generator itself wrote, or (b) reachable by the
   prefix-sweep-plus-cascade rule in (6). There is no "delete everything in this project" mode and no
   free-text id list accepted for deletion.
8. **Write attribution.** All generator writes ride the same single service-account session as the
   rest of the BFF (D4) — ALM-side `owner`/`detected-by`/`vc-checkin-user-name` fields resolve to
   whichever seeded project user the generator's `UsersList` strategy picked (§5), not automatically to
   the service account, except for fields the server always stamps with the calling identity
   regardless of payload (`req-trace.owner`, `defect-link.owner`, per `alm-api-reference.md` §6.3/§6.5
   — these will show the service account, an honest, documented limitation carried from D4).
9. **Secrets never logged.** The generator MUST NOT log the service-account key/secret, session
   cookies, or XSRF token at any log level, including debug. This is delegated to and enforced by the
   D7 write-safety component's masking rule; the generator engine MUST NOT bypass D7 by constructing
   its own HTTP calls.

---

## 3. Run model

- **Seedable PRNG.** A single 64-bit seed (user-supplied or generator-assigned and echoed back)
  drives every stochastic decision — record counts within configured ranges, distribution sampling,
  lorem-ipsum-style text generation, field-value picks. The engine MUST use one deterministic PRNG
  stream, seeded once per run, and MUST NOT reseed from wall-clock time anywhere in the hot path
  (wall-clock is permitted only for the non-deterministic parts of the *run marker*, `<runid>`, and
  for genuinely-current fields like `creation-time` where the plan doesn't pin a synthetic date).
- **Generation plan** — a declarative config (YAML/JSON), not code: per-entity counts or count *ranges*,
  hierarchy shape parameters (requirement tree depth/fanout, test-folder depth), coverage/link density
  knobs (§7), the target `(domain, project)`, the provenance prefix override, and feature toggles
  (`richText.embeddedImages`, `targetRelCycle` — default off per §9; test-parameter generation is
  **not** gated behind a capability flag as of Probe 9 — it is ordinary REST, on by default like
  `design-step` — see §4/§6).
- **Plan → resolved DAG → execution.** The plan is first resolved into a concrete, ordered list of
  entity-creation "nodes" (§4) with actual counts (ranges sampled once, deterministically, from the
  seed) — this resolved DAG is what dry-run previews and what the manifest is checked against.
  Execution then walks the DAG level by level (a level = a set of nodes with no unresolved
  dependencies among themselves) as a **per-row loop**: one single-entity write via D7, then that
  row's outcome settled — `COMMITTED` with an id, or `UNKNOWN` resolved by verify-by-query (§8) —
  then the manifest entry flushed, then the next row. A level MUST NOT begin until every write in the
  previous level has been confirmed (response `id` or post-5xx verification); a row whose outcome
  stays unresolved halts the run rather than letting children point at an id nobody has. *(Corrected
  2026-11-26: this paragraph used to justify the level barrier by bulk writes being
  non-transactional. There are no bulk writes on this deployment — a multi-entity JSON body 500s and
  the XML `<Entities>` wrapper is refused 400, while the single-entity form commits 201
  (`live-probe-log.md` probe 29). Writes are one row per request, full stop.)*
- **Throughput is one request per row, plus a verification read for every 5xx.** ⚠️ Coverage writes
  on this deployment **always** answer 5xx and commit (probes 38, 39), so every coverage row costs at
  least two requests. No per-write latency has been measured — any rows-per-minute estimate is
  **UNVERIFIED** until P4a's first sandbox run records one; size plans and the progress UI accordingly
  and do not promise a duration. Execution is **sequential** in P4a. One API key holds 50+ concurrent
  sessions (probe 10), so parallel writers are possible later, but whether ALM tolerates concurrent
  writes into one tree without the field-order-style opaque 500s is UNVERIFIED — measure before
  parallelising.
- **Checkpointing.** The manifest is an append-only log (entity type, ordinal, resolved payload
  digest, server-assigned id, timestamp) flushed after every confirmed write, not batched — a crashed
  or killed run can be resumed by replaying the plan, skipping any node whose manifest entry already
  exists, and picking up at the first unconfirmed node. Resume MUST re-verify (GET) the last
  manifest-confirmed id before trusting it, in case the crash happened between the write succeeding and
  the flush landing.
- **Dry-run output** = the full resolved plan preview: exact per-entity counts, the DAG shape, and at
  least one fully-rendered sample record per entity type (complete field values as they would be sent,
  including the deterministic field order of §8) — enough for a reviewer to judge the plan without any
  network call beyond the metadata/root-discovery reads already required to resolve the plan.

---

## 4. Creation-order DAG

Reproduces the verified DAG from `alm-data-model.md` §2.11, annotated with per-node status and the
exact minimal field set each node writes (from `alm-data-model.md` §3 and `alm-api-reference.md` §6
recipes). **Clarification on D6's linear phrasing**: D6 lists the order as "releases/cycles/milestones
→ requirements (+traces) → test tree → coverage → test-lab chain → runs → defects + links." The
underlying DAG is not a single chain — releases/milestones, requirements, and the test tree are three
**independent branches** that only join at (a) `requirement-coverage` (needs a requirement *and* a
test) and (b) `requirement.target-rel`/`target-rcyc` (needs a requirement *and* a release; write
grammar verified by probe 33, still off by default behind `targetRelCycle`, §9 — corrected
2026-11-30). D6's list is a valid topological sort of that DAG, not evidence of a direct
release→requirement dependency. The branches are independent, so their levels may be interleaved in
any order; P4a still executes them **one row at a time** (§3 — corrected 2026-11-26, previously
"parallel levels").

**Roots (corrected 2026-11-26).** Every tree root is discovered at runtime with
`{parent-id[-1]}` **first, falling back to `{parent-id[0]}`** — never `{parent-id[0]}` alone, which
for `test-set-folders` silently returns **Recycle Bin** (HTTP 200, one row) and for `release-folders`
returns nothing (probe 15). Root ids differ per tree (0, 1, 2 on the sandbox), which is why they are
discovered, not hardcoded; the ids shown below are the sandbox's, for orientation only.

```
release-folder (root: id 1 "Releases" on the sandbox, probe 15 — discover, never hardcode)
  └─ release            name, start-date, end-date, parent-id            VERIFIED  [api-ref §6.7]
       ├─ release-cycle name, start-date, end-date, parent-id            VERIFIED  [api-ref §6.7]
       │                (dates MUST fall inside parent release's window — server-enforced 500 otherwise)
       └─ milestone     name, parent-id (=MS_RELEASE_ID, i.e. the release id),
                        start-date (MS_START_DATE), end-date (MS_DUE_DATE)    VERIFIED  [data-model §2.8]
                        (corrected 2026-11-30: all four are metadata-required and the committed
                         probe-5 body carried both dates — r2-milestone-create.json. Note the end
                         date's physical name is MS_DUE_DATE. Whether ALM refuses a milestone
                         outside its release's window is UNVERIFIED — probe 43(2); sample inside
                         it anyway. PENDING probe 43 for AlmEntityBody's field order, §0)

requirements/0 "Requirements" (root VERIFIED; its parent -1 is a sentinel, not a row — probe 27)
  └─ requirement        name, parent-id, type-id                        VERIFIED  [api-ref §6.1]
       │   (type-id resolved from customization/entities/requirement/types — never a hardcoded id)
       ├─ req-trace         from-req-id, to-req-id                      VERIFIED  [api-ref §6.3]
       │   (no name field — provenance transitive via both endpoint ids)
       ├─ requirement-coverage  requirement-id, test-id, entity-type="test"  VERIFIED [api-ref §6.2]
       │   (needs a test to exist first — cross-branch join; no name field)
       │   ⚠️ ALWAYS answers 5xx and commits on this deployment (probes 38, 39) — every
       │   coverage row goes through verify-by-query; a duplicate is a 500 that commits nothing
       │    └─ test-config-coverage  AUTO-CREATED side effect, do not POST directly; deleted with
       │                             its coverage (probe 38)          VERIFIED (side-effect only)
       └─ target-rel / target-rcyc   multi-value Reference fields ON the requirement, written as a
                                     post-create PUT — VERIFIED (probe 33; corrected 2026-11-30, was
                                     "write path UNVERIFIED"): one `values` entry per id; a
                                     comma-joined string is a 500. Off by default (`targetRelCycle`, §9)

test-folders/2 "Subject" (root VERIFIED, project-specific — discover at runtime, never hardcode)
  └─ test-folder        name, parent-id                                 VERIFIED  [data-model §3]
       │   (⚠️ the ROOT folder accepts folders but NOT tests — 500 "Test can't be created in the
       │    root subject folder", probe 38; always create at least one test-folder first)
       └─ test          name, parent-id, subtype-id="MANUAL"            VERIFIED  [api-ref §6.4]
            ├─ test-parameter  parent-id(=test id), name, ref-count=0   VERIFIED  [probes 9, 41]
            │   (Route A — preferred, deterministic. Flat POST test-parameters
            │    with parent-id is what Alt-ALM's ParameterService uses (probe 41,
            │    P2 #45); the nested tests/{id}/test-parameters form also works
            │    (probe 9). ⚠️ duplicate name on one test, CASE-INSENSITIVE, is a
            │    500 that commits nothing → REJECTED via AlmKnownRefusals; the
            │    plan resolver MUST make names unique per test ignoring case)
            │    └─ step-parameter  used-by-owner-type ∈ {design-step, test},
            │         used-by-owner-id = that design-step or test id,
            │         parent-id = THIS test-parameter's id [TRAP, not the
            │         test/design-step id], actual-value (Memo, full
            │         <html><body> document)          VERIFIED  [probe 9.5]
            │         (corrected 2026-11-30: probe 9's 201 body carried all
            │          four fields, in that order. ⚠️ PENDING probe 44: that
            │          201 was against a TOKEN-registered parameter only; a
            │          Route-A-only parameter is UNVERIFIED, §0. No name
            │          field — provenance is transitive, §2.5)
            ├─ design-step  name, parent-id, description, expected      VERIFIED  [api-ref §6.4]
            │   (P4a writes plain HTML text with NO parameter tokens — the
            │    `<<<name>>>` token, Route B, is deferred to P5, §6;
            │    corrected 2026-11-30. If any literal `<`/`>` appears it
            │    MUST be entity-encoded, §6)
            └─ test-config   DEFERRED for direct create — UNVERIFIED (§9, data-model §2.6);
                              generator relies on the implicit default config a test carries

[P4b] test-set-folders/0 "Root" (root VERIFIED; {parent-id[0]} returns Recycle Bin here — probe 15)
  └─ test-set-folder    name, parent-id (type LookupList, not Number — see §5 trap)   VERIFIED
       └─ test-set      name, subtype-id="hp.qc.test-set.default", parent-id  VERIFIED [api-ref §6.7b]
            └─ test-instance  test-id, cycle-id(=test-set id, TRAP), subtype-id  VERIFIED
                 └─ run   NO name field, server-assigned "Fast_Run_<M>-<D>_<HH-MM-SS>",
                          created ONLY via PUT test-instance.status (Fast_Run synthesis) — direct
                          POST runs is a VERIFIED dead end (8 failed attempts, api-ref §6.7b).
                          Provenance rides ENTIRELY on the parent test-instance/test-set prefix;
                          the run's own name can never carry ALTALM-GEN-*.
                      └─ run-step  AUTO-COPIED from design-steps on synthesis, no independent
                                   create attempted by the generator (§9)   VERIFIED (synthesis path only)

defect                name, detected-by, creation-time, severity          VERIFIED  [api-ref §6.5]
  └─ defect-link       first-endpoint-id, second-endpoint-id,
                       second-endpoint-type ∈ {defect, requirement, test, test-set, test-config}
                       VERIFIED (probe 38; corrected 2026-11-26 — was "only 2 confirmed values").
                       test-instance / run / run-step remain UNVERIFIED.
                       ⚠️ which endpoint is "first" depends on the side you link from (probe 38) —
                       build the body through D7's relation-derived link shape, not by hand.
                       ⚠️ a duplicate link is a 500 that commits nothing, and verification then
                       finds the pre-existing row — the plan resolver MUST never emit a duplicate pair.
                       (no name field — provenance transitive via both endpoint ids)

attachment (any entity id; hand-built multipart, file part last, through D7's upload — probe 40)  VERIFIED
  (used by the rich-text/image strategy, §6, not a standalone generator node)
```

**Execution levels** (each level's writes MUST complete/verify before the next begins, per §3; the
order below is one valid sequence, executed row by row):
`[release-folder]` → `[release]` → `[release-cycle, milestone]` (parallel with) `[requirement]` and
`[test-folder]` → `[requirement's children: req-trace]` and `[test]` → `[design-step, test-parameter]`
(parallel — test-parameter does not depend on design-step) → `[step-parameter]` (needs the owning
`test-parameter` id; may reference either a `design-step` or the `test` via `used-by-owner-id`) and
`[requirement-coverage]` (needs both requirement and test levels done) → **[P4b]** `[test-set-folder]`
→ `[test-set]` → `[test-instance]` → `[run via Fast_Run PUT]` → `[defect]` → `[defect-link]`. In P4a
the bracketed P4b levels are simply absent; `defect` and `defect-link` follow coverage directly.

---

## 5. Field-type → strategy matrix

Per `alm-data-model.md` §4 and `alm-api-reference.md` §8 (8 types, no Boolean). For every field the
strategy dispatch is: **skip if `System=true AND Editable=false`** (191 of 432 probed fields —
non-negotiable, never write `id`, any `vc-*`, any `has-*`, `last-modified`, or a `Size=99999`
virtual/computed field) → else dispatch by `Type`.

⚠️ *(Corrected 2026-11-26.)* This used to say "look up `Required` to decide whether omission is
legal". **Metadata does not describe writes reliably**: `test-parameter.ref-count` is
`required:false, editable:false` and the create 500s without it (probe 9). Which fields a create
needs is decided per entity from the probe-verified recipes (§4's minimal field sets), and D7's single
missing-required-field retry covers a field metadata failed to declare. The BFF's
`AlmWriteValidator` deliberately does **not** enforce `required` or `editable`; it **does** check
lookup-list membership (since 2026-08-20), softened — an unreadable list set, an empty list, or
`listId == 0` validates nothing. Reference and user existence are not checked. The generator picks
list values from the real lists (below), so its writes pass the validator either way.

| Type | Strategy | Constraints / traps |
|---|---|---|
| **String** | Bounded lorem-style text generator, length capped by the field's `Size` (skip cap if `Size=-1` or `99999` — those are never written anyway, previous rule) | Most flag-shaped Strings (`has-*`, `attachment`) are read-only/system — filtered out before dispatch, never hit this row [data-model §4] |
| **Memo** | Full rich-text block per §6 below | Uniformly `Size=-1`. Stored as complete `<html><body>…</body></html>` doc, not a fragment [api-ref §7] |
| **Number** | Integer/decimal in a plan-configured range; for id-like Number fields that are actually foreign keys (e.g. `requirement-id` on `requirement-coverage`), pull from the manifest of already-created ids for that entity type, never randomly | `run.cycle-id` is typed `String` despite being numeric-looking — send as a JSON string, not a bare number, in every field regardless of declared type (the whole envelope is string-typed) [data-model §2.7] |
| **Date** | `yyyy-MM-dd` literal, sampled from a plan-configured window | Release-cycle dates MUST be sampled inside the parent release's own `start-date`/`end-date` window — server-enforced 500 otherwise [api-ref §6.7]. No documented timezone rule — `UNVERIFIED`, treat as server-local |
| **DateTime** | `yyyy-MM-dd HH:mm:ss` literal | Same format rule as Date; no separate timezone finding beyond Date's `UNVERIFIED` note |
| **LookupList** | Fetch valid values for the field's `List-Id` at runtime — **one** `GET customization/used-lists` returns every list with its items inline (39 lists / 125 items on the sandbox, live-verified 2026-08-20; corrected 2026-11-26 from a per-list `used-lists/{id}/items` read). Not the unrelated `list-items` project-entity collection. Weighted-random-pick per §7's distribution defaults. ⚠️ Casing is mixed within one object (PascalCase list, lowerCamel items). An empty list or `listId == 0` → leave the field unset rather than invent a value | List-Ids are per-instance — **never hardcode a list id or its item values**. `test-set.parent-id` (`CY_FOLDER_ID`) and `test-set-folder.parent-id` (`CF_FATHER_ID`) are typed `LookupList` even though semantically they are tree-parent references — the generator must still write the target folder's id as the value despite the type oddity [data-model §4] |
| **UsersList** | Pick uniformly (or per §7 weighting) from the pool of project users seeded by the pre-run **user-seeding step** (`POST /qcbin/v2/sa/api/site-users` then `POST .../projects/{p}/users`, both confirmed reachable under the sandbox's Customer Admin role) [data-model §6, api-ref §6.9] | Without seeding, every `UsersList` field (77 fields across 11 entities) degenerates to the single existing project user — the generator MUST run (or the operator MUST have already run) user seeding before any plan with `count > 1` unique-user expectations |
| **Reference** | Foreign-key pull from the manifest of already-created ids of the referenced entity type, honoring the DAG level ordering of §4 | Only 2 fields in the whole probed model are multivalue — both `Reference`, both on `requirement` (`target-rel`, `target-rcyc`). *(Corrected 2026-11-30 — was "write path UNVERIFIED, deferred".)* The write grammar is verified (probe 33): **one `values` entry per id** (`[{"value":"1005"},{"value":"1006"}]`); a semicolon-joined string also stores both but is not used; a comma-joined one is a 500. Through Alt-ALM's record API an **empty array clears** the field (`AlmEntityBody` sends it as one empty value, `[{"value":""}]`, the form probe 33 verified). Still off by default behind `targetRelCycle` (§9) [data-model §2.10, §4] |

**UDF handling.** `user-NN` fields (physical `XX_USER_NN`, ≤99 per entity, memo UDFs capped at 5 or
15 with `EXTENDED_MEMO_FIELDS=Y`) are discovered from the same
`customization/entities/{entity}/fields` metadata call as every other field and carry a normal `Type`
attribute — the dispatch table above applies to them unmodified; there is no UDF-specific code path
[api-ref §6.8].

---

## 6. Rich-text block grammar

Memo fields (`description`, `req-rich-content`, design-step `description`/`expected`, etc.) are
generated as **complete HTML documents**, `<html><body>…</body></html>`, never a bare fragment
[api-ref §7]. The sanitizer is deployment-specific (`sanitizer-whitelist.xml`, not universal) but the
following subset was directly verified on the sandbox and is the grammar the generator MUST target:

**Survives intact**: `<font color>`, inline `style=` attributes, `href` on `<a>`, `<table>`/`<tr>`/
`<td>` (gains an implicit `<tbody>` wrapper the generator did not write — expected, not a bug),
already-double-escaped entity text (preserved literally, not re-decoded). Inline tags (`<b>`, `<i>`,
`<u>`, `<font>`, `<a>`, `<span>`) are not reformatted; block tags (`<body>`, `<ul>`, `<li>`, `<table>`,
`<tr>`, `<td>`, `<div>`) get whitespace/pretty-print normalization inserted around them.

**Stripped**: `<script>…</script>` removed entirely. A bare filename or relative-path `<img src>`
loses only its `src` attribute (tag survives, attribute silently dropped) — never generate a relative
`img src`.

**Untested (`UNVERIFIED`, do not rely on)**: bare top-level `<style>` blocks, inline event-handler
attributes (`onclick=` etc.) — the generator SHOULD NOT emit either until probed.

**Parameter tokens (P5 — not emitted in P4a; corrected 2026-11-30).** P4a design-steps carry plain
HTML text and **no** `<<<name>>>` tokens (`implementation-plan.md` P4 scope: "plain text only, no
`<<<param>>>` tokens yet — P5"). The rule below binds whenever tokens are emitted, i.e. from P5.
A raw `<<<name>>>` token is parsed by the sanitizer as a malformed tag and
collapses to `<<>>`, destroying the parameter name. The generator MUST HTML-entity-pre-encode the
angle brackets — send `&lt;&lt;&lt;name&gt;&gt;&gt;` — which survives round-trip intact and still
flips `has-params="Y"` [data-model §6, api-ref §6.4]. **General rule, not just for parameters**: any
literal `<`/`>` in free text the generator did not itself construct as valid, whitelisted markup MUST
be entity-encoded before insertion, to avoid the same malformed-tag collapse on arbitrary generated
text.

**Parameter authoring — retracted gap, now in scope (Probe 9).** §9's previous "Test-parameter
*definition*" row treated this as REST-unreachable and OTA-gated; that was wrong (`live-probe-log.md`
Probe 9). The generator **MUST use Route A** — a direct `POST tests/{testId}/test-parameters` create
(body: `name` + `ref-count`; `parent-id` comes from the URL), or equivalently the flat
`POST test-parameters` with `parent-id` + `name` + `ref-count` = 0 that Alt-ALM's `ParameterService`
uses (probe 41, verified live 2026-11-26) — as the authoritative way to define a
parameter, because it is deterministic and does not depend on the sanitizer or on the design-step's
free text. *(Corrected 2026-11-30 — this used to say the entity-encoded token "still MUST be emitted
in step text for UI-authenticity".)* The token is **deferred to P5** with the rest of rich-text
authoring (`implementation-plan.md` P4 "Out of scope"); **P4a uses the direct test-parameter create
route only** and emits no token. When P5 adds it (it also registers a `test-parameter` as a side
effect, "Route B" in `api-ref §6.4`), the generator's manifest tracking and provenance MUST still key
off the Route A id, not off text-parsing the token back out of the step. Per-step values are then
written via `POST step-parameters` with the four fields probe 9.5's 201 body carried *(corrected
2026-11-30 — the body used to list only two)*: `used-by-owner-type` (`design-step` or `test`, both
201), `used-by-owner-id` = the owning design-step or test id, `parent-id` = the Route A
`test-parameter` id (**not** the test/design-step id — this was the shape bug that produced the
original false "no REST path" conclusion), and `actual-value` (Memo, a full `<html><body>`
document). ⚠️ Probe 9 posted that body only against a parameter the token had registered; against a
Route-A-only parameter with no token in any step it is **UNVERIFIED** until probe 44 (§0). If probe 44
fails, step-parameters leave P4a for P5, where Route-B tokens exist. Default values are written via
`PUT test-parameters/{id}` with `default-value`
(Memo, same sanitizer as any other memo field). **Write hazard**: `ref-count` is metadata
`editable:false, required:false` but omitting it on create 500s with `"missing required field
TP_REF_COUNT"` — the generator MUST always send it (`api-ref §3.6`).

**Embedded images** — two confirmed, REST-only paths, either usable by the `richText.embeddedImages`
plan toggle (default off, §9). *(Note 2026-11-26: Alt-ALM's built upload is path 2, hand-built
multipart through `AlmWriteClient.upload` (probe 40); the generator MUST call that rather than build
its own request. Probe 40 also showed ALM silently renames a duplicate filename (`a.txt` → `a1.txt`),
so the `<img src>` MUST use the name ALM returns, not the name sent.)*
1. Upload via `application/octet-stream` + `Slug: <filename>` (`ref-subtype=0`), then reference it with
   an **absolute REST attachment URL** in `<img src>` (a relative path or bare filename silently drops
   the `src` attribute, per above).
2. Upload via hand-built `multipart/form-data` with `ref-subtype=1` (explicit boundary, CRLF
   discipline, text parts first, `file` part **last**, `Content-Type: image/png` on the file part —
   PowerShell's `-Form` constructor is known to fail here; whatever HTTP client Alt-ALM's BFF uses
   MUST be integration-tested against the real server before relying on this path, per D2's named
   multipart risk), then reference it via that same absolute URL or a `data:` URI — both confirmed to
   survive intact [api-ref §6.6, data-model §6].

**ATTACHED images — BUILT 2026-12-03 (P6, user-approved 2026-12-02); plan option `attachedImages`, default off.** What
ships today is inline (`InlineImage`: a seeded PNG as a `data:` URI, inside the defect description; P5). The attached
variant needs ordering the inline one avoids, because the attachment's address exists only after both the defect
and the upload:

1. **Row kinds.** A new `Kind.VALUE` entity `MEMO_IMAGE` (collection `attachments`), keyed off its defect node by a
   `FieldValue.Ref`. Its plan payload is the seed slice only - the PNG is **re-drawn** from the seed at send time
   (`InlineImage.barChart` is deterministic, no timestamp), so the bytes never enter the plan or its digest.
2. **Order.** The defect is created WITHOUT the image block; then the `MEMO_IMAGE` row uploads
   `ALTALM-GEN-<run>-DEF-nnn-chart.png` through `AlmWriteClient.upload` (`ref-subtype=1`, probe 40). Then it does a
   `PUT` of the description with `<img src>` = the **absolute REST URL of the name ALM STORED** (probe 40 renames
   duplicates; probe 37 resolves memo images by filename). The executor already has a two-write row, `RUN`.
3. **Resume/verify.** FOUND = an attachment of the defect whose name starts with the generated name and whose size
   equals the re-drawn PNG's (the same rule `AttachmentService` uses for a 5xx upload). The memo `PUT` is
   idempotent, so a resume re-sends it.
4. **Cleanup** - ✅ **deleting a defect deletes its attachments** (probe 58, 2026-12-03: by-parent query 1 -> 0,
   the attachment's own id -> 404). The existing defect cleanup therefore covers `MEMO_IMAGE` rows; cleanup only
   has to recognise them as gone with their defect, as it does a run with its instance (probe 51).
5. **Toggle.** `Options.attachedImages` (boolean, needs `richText`), defaulting to off - inline - so existing plans and their digests do not change. ⚠️ Carry it through
   `GenerationPlan.withDateAnchor`: the P5 live run found a shorter `Options` constructor there silently resetting
   `richText` on every preview.

**Round-trip validation MUST compare canonicalized HTML, never raw bytes** — implicit `<tbody>`
insertion and whitespace pretty-printing are expected, not failures [api-ref §7].

---

## 7. Distribution defaults

Design defaults for the generation plan — **tunable knobs, not API facts**, each overridable per-plan.
No citation applies to this section beyond the structural constraints already stated above (e.g. cycle
dates must stay inside the release window regardless of the distribution chosen).

| Knob | Default shape | Notes |
|---|---|---|
| Requirement tree depth | 3–4 levels | Root-level nodes typed `Folder`/`Group`; leaf-level nodes typed `Functional` or `Testing` so they carry direct coverage eligibility. ⚠️ The plan names types by **name**; their `type-id`s are resolved at runtime from `customization/entities/requirement/types` (corrected 2026-11-26 — the ids 1/2/3/5 written here before are the sandbox's and are per-project customization, ADR 0005). A plan naming a type the project lacks is a plan-validation refusal, not a fallback |
| Requirement tree fanout | 2–6 children per non-leaf node, right-skewed (most nodes near the low end) | Avoids a uniformly-bushy, unrealistic tree |
| Test-folder tree depth/fanout | 2–3 levels, 3–8 tests per leaf folder | Mirrors typical "module → sub-feature → tests" shapes |
| Requirement coverage density | 60–80% of coverage-eligible requirements (type Functional/Testing/Performance/Business Model) linked to ≥1 test | Remaining 20–40% intentionally left uncovered — realistic gap for coverage-report testing |
| Cross-requirement trace density | 5–15% of requirement pairs within the same subtree linked via `req-trace` | Directed edges, no attempt to avoid cycles (real ALM data has cycles too) |
| Defect status mix | New 40% / Open 25% / Fixed 15% / Closed 15% / Rejected 5% | REST bypasses workflow scripts by default (`CLIENT_TYPES_BYPASS_REST_WF`, api-ref §6.11) so any status is settable directly — the generator must synthesize this mix itself, no server-side state machine to lean on |
| Defect severity mix | 1-Low 30% / 2-Medium 35% / 3-High 20% / 4-Critical 10% / 5-Urgent 5% | Values are literal list strings (e.g. `"1-Low"`), fetched from the real list at runtime per §5, not hardcoded — this row states relative weights only |
| Run pass/fail mix (post Fast_Run) | Passed 65% / Failed 20% / No Run 10% / Blocked 5% | Set via a second `PUT test-instances/{id}` status call after synthesis, or via `status` on the synthesized run/run-steps directly |
| Cross-link density (defect-links) | 5–10% of generated defects linked to another defect, a requirement, or a test | Default split ~50/30/20 defect↔defect / defect↔requirement / defect↔test. `test-set` and `test-config` are also verified endpoint types (probe 38) and available as knobs, but P4a creates neither, so they default to 0 |

---

## 8. Write mechanics (delegated to the D7 write-safety component)

The generator engine is a **caller** of D7, not a reimplementation of it — one client, one test suite,
per the lead brief. What the generator relies on D7 for, and what it must supply on top:

- **Ordered serialization**: D7 owns per-entity-type deterministic `Fields` array ordering (§3.2,
  `alm-api-reference.md` — wrong order produces opaque NPE-style 500s, e.g. requirement create only
  succeeds as `name, parent-id, type-id`, every other tried order fails). The generator supplies field
  *values*; D7 supplies the *order*. The generator MUST NOT construct its own `Fields` array
  serialization bypassing D7.
- **XSRF**: handled transparently by D7's session manager; the generator never touches the token.
- **5xx-verify-by-query with dedup on retry**: an HTTP 5xx on any generator write is "unknown outcome,"
  never "failed" (`alm-api-reference.md` §3.3 — a real leftover row was found this way in probing).
  *(Corrected 2026-11-30 — this used to say "D7 performs the verify-by-GET".)* The write client does
  **not** know what identifies a row, so it cannot verify on its own: the **caller** supplies a finder
  (`AlmWriteClient.verify(result, finder)`, a read that returns the id if the row exists). A found row
  sets `verifiedId` but the outcome deliberately stays `UNKNOWN` ("the row exists" is not "this write
  succeeded"). ⚠️ A finder that **throws** leaves the result `UNKNOWN` and unresolved — the write was
  already sent, so a failed read says nothing about whether it committed (commit 49709f4; before it,
  the exception escaped as a 400/500 that read as "failed, retry"). The generator treats an unresolved
  `UNKNOWN` as a halt (below) and on resume runs find-before-create. The generator's contribution is
  making that verification query cheap and unambiguous: deterministic, prefixed names (§2.4) mean the verify query
  is an exact `{name["ALTALM-GEN-<runid>-REQ-014"]}` lookup, not a fuzzy match. For unnamed join
  entities (req-trace, requirement-coverage, defect-link), the dedup key is the tuple of foreign keys
  (e.g. `from-req-id`+`to-req-id`) queried via the same mechanism.
  ⚠️ Verification is only sound if the generator never asks for something that already exists: ALM
  refuses a duplicate link (all three link collections) and a case-insensitive duplicate test-parameter
  name with a **500 that commits nothing** (probes 38, 41). For parameters, `AlmKnownRefusals` turns
  that 500 into `REJECTED`; for links it does not (yet), so a query would "verify" the pre-existing row
  as this write's success. The plan resolver therefore MUST emit unique link tuples and
  case-insensitively unique parameter names per test, and link endpoints are only records this run
  created.
- **One row per request — no bulk** *(corrected 2026-11-26; replaces the former "bulk usage policy")*.
  The previous text planned same-level bulk batches capped at 2000 with 409 per-item `BulkEntry[]`
  recovery. That API is not available here: a multi-entity JSON body is parsed as one entity and 500s,
  the XML `<Entities>` wrapper is refused 400, bulk `PUT` fails the same way, and nothing commits
  (probe 29). The generator issues exactly one single-entity write per manifest row, settles its
  outcome, flushes the manifest, and moves on. A row that ends `REJECTED` is marked `FAILED` in the
  manifest and, per plan configuration, either skipped (its dependants skipped too, and recorded as
  such) or stops the run; a row that ends unresolved `UNKNOWN` always stops the run. It MUST NOT
  proceed to a dependant with a gap in the manifest.
- **Paging for verification reads**: `page-size`/`start-index` (1-based), default 100, silently capped
  at 2000 (`alm-api-reference.md` §4.4; `page-size=max` exists, out-of-range is 404 not 400, probe 15)
  — the generator's cleanup-by-prefix-sweep (§2.6) and any verification query MUST page through full result sets rather than assuming a single page holds every
  match, especially on a project that has accumulated multiple prior runs' orphans.

---

## 9. Gaps & deferred features

Each item below is off by default in the MVP plan schema (§3) and requires an explicit capability flag
or is entirely out of scope, with its evidence pointer.

| Gap | Status | Evidence | MVP treatment |
|---|---|---|---|
| ~~**Test-parameter *definition*** — REST-unreachable — every create shape returns 500 "Test parameter does not exist," even after entity-encoded tokens flip `has-params=Y`~~ | **RETRACTED 2026-08-13 (Probe 9) — CLOSED, no longer a gap.** A missed `test-parameters` collection defines the object directly; the original failure was a `parent-id` shape bug. No capability flag or OTA dependency needed | `live-probe-log.md` Probe 9; `alm-data-model.md` §6, §7; `alm-api-reference.md` §6.4, §3.6, §9 | **No longer deferred.** The generator authors parameters via Route A (`POST tests/{testId}/test-parameters`) as an ordinary DAG node alongside `design-step` (§4), records per-step values via `POST step-parameters`, and sets defaults via `PUT test-parameters/{id}`, per §6 above |
| **BPT (Business Process Testing)** | `components` → 403 license-gated; `business-components` → 404 | `alm-data-model.md` §6.7b; `live-probe-log.md` Probe 6 | Out of scope for the MVP entirely; OTA-fallback candidate, not planned before D3's bridge exists |
| **Mail** (`POST .../{id}/mail`) | Body shape genuinely undocumented — 3 JSON shapes + 1 XML shape all failed | `alm-api-reference.md` §9 | N/A to record generation; not attempted |
| **`requirement.target-rel`/`target-rcyc`** (and the parallel `requirement-target-releases`/`-cycles` collections) | **Write grammar VERIFIED on the requirement's own fields (probe 33; corrected 2026-11-30, was "UNVERIFIED, neither probed")**: `supportsMultivalue=true`, `editable=true`, one `values` entry per id, comma-joined → 500; clearing works. The separate `requirement-target-*` collections remain unprobed and are not used | `live-probe-log.md` probe 33; `alm-data-model.md` §2.10 | Optional, behind the `targetRelCycle` flag (default off): a post-create `PUT` on the requirement, after its release branch settles |
| **`test-config` direct create** | UNVERIFIED — existence and the auto-bound relationship on synthesized runs are confirmed; a from-scratch `POST test-configs` was never probed | `alm-data-model.md` §2.6, §3, §7 | Generator never POSTs `test-configs` directly; relies on the implicit default config every test carries |
| ~~**`release-folder` root** — UNVERIFIED~~ | **CLOSED (probe 15).** Root is id 1 `Releases`, parent `-1`, on the sandbox; `{parent-id[0]}` returns *nothing* for this tree | `live-probe-log.md` probe 15 | Generator discovers it with the §4 rule (`{parent-id[-1]}` first, then `{parent-id[0]}`) like every other tree — corrected 2026-11-26 from "MUST run `{parent-id[0]}`", which is the query that fails here |
| **`run-step` independent CRUD** | Only the Fast_Run auto-copy path is confirmed; standalone POST/PUT/DELETE never probed | `alm-data-model.md` §3, §7 | Generator never attempts a standalone run-step create; run-steps only ever appear via Fast_Run synthesis, then may be PUT to set status per §7's pass/fail mix |
| **`defect-links` beyond the verified five** | `defect`, `requirement`, `test`, `test-set`, `test-config` create live (probe 38); **`test-instance`, `run`, `run-step` VERIFIED by probe 54 (2026-12-02)** - not yet generated | `live-probe-log.md` probe 38 | Generator restricts defect-link generation to the five verified types (corrected 2026-11-26 from two). The other three are a P4b probe once Fast_Run data exists |
| **Duplicate-link 500 as a known refusal** | A duplicate link is a 500 that commits nothing (probe 38), but it is not on the `AlmKnownRefusals` list, so verification reports the pre-existing row as success | `live-probe-log.md` probe 38 | Avoided by construction (unique tuples, §8). Adding it to `AlmKnownRefusals` needs its own probe that re-reads the collection, per that list's evidence rule |
| **Direct `POST runs`** | Definitively FAILS (8 attempts, two distinct 500 modes) — not a gap so much as a closed door, restated here because it shapes the entire Test Lab strategy | `alm-data-model.md` §2.9; `alm-api-reference.md` §6.7b | Generator exclusively uses `PUT test-instances/{id}.status` (Fast_Run synthesis); direct run POST is never attempted, not even as a fallback |

---

## 10. Acceptance criteria (generator MVP)

Testable statements; each should map to an automated check in the eventual test suite.

1. **Refusal is total.** Given a plan targeting a `(domain, project)` absent from the allowlist,
   invoking the generator in either dry-run or execute mode performs **zero** non-`GET` HTTP calls and
   returns a single, specific refusal error.
2. **Dry-run never writes.** Given a valid, allowlisted plan invoked without the execute flag, network
   capture shows zero `POST`/`PUT`/`DELETE` calls; the returned preview shows exact resolved counts per
   entity type and at least one fully-rendered sample record per entity type in the plan.
3. **Determinism.** Two executions of the same plan with the same seed against a clean sandbox produce
   field-for-field identical outgoing payloads (excluding server-assigned ids/timestamps and the
   run-scoped `<runid>` marker itself).
4. **Provenance coverage.** Every created record that has a textual field carries the configured prefix
   in that field; every created record that does not (req-trace, requirement-coverage, defect-link,
   step-parameter, run, run-step) is reachable from a prefixed ancestor via its foreign keys, as enumerated in §4.
5. **Cleanup completeness and safety.** Running manifest-replay cleanup after a live run deletes 100%
   of that run's manifest ids and zero records outside the manifest; running prefix-sweep cleanup
   against a project containing both generator output and pre-existing unprefixed data deletes only the
   prefixed records and their cascaded unnamed children, leaving unprefixed record counts unchanged.
6. **No bare deletion path.** There is no code path by which the generator issues a `DELETE` (single or
   bulk `ids-to-delete=`) using an id that came from neither the manifest nor the prefix-sweep cascade
   of §2.6.
7. **DAG ordering holds.** Across a full-plan execution, no write for a dependent entity (e.g.
   `requirement-coverage`) is issued before its prerequisite entity's (e.g. the `test`) creation has
   been confirmed (response `id` or post-5xx verify-by-query) in the manifest.
8. **Fast_Run exclusivity.** Zero direct `POST runs` calls are ever issued by the generator; every
   `run` in a generated dataset originates from a `PUT test-instances/{id}.status` call, and its
   `run-step` children match the source test's `design-step` count exactly.
9. **UsersList realism.** When user-seeding has been run for a plan with `count > 1` unique-user
   expectation, no two `UsersList`-typed fields across the generated dataset that were independently
   sampled resolve to the same single degenerate user (barring intentional low-cardinality plans).
10. **Rich-text survivability** *(P5 — P4a emits no parameter markers, §6; corrected 2026-11-30)*.
    Every generated design-step containing a parameter marker round-trips
    with the marker's name intact (canonicalized-HTML comparison, not byte-equality) and its owning
    test/design-step shows `has-params="Y"`.
11. **Release-cycle date containment.** No generated `release-cycle` is ever rejected by the server's
    date-window validation — i.e., the Date-strategy sampler for cycle dates always draws from inside
    the already-created parent release's `start-date`/`end-date`, verified by zero 500s of the
    "start date cannot be later than release's end date" shape across a full run.
12. **5xx dedup.** Injecting a simulated 5xx on a single write during a test run results in exactly one
    committed record for that logical (seed, entity-type, ordinal) key — never zero (silent failure)
    and never two (duplicate from a naive retry).
13. **Parameter authoring end-to-end.** For every generated design-step whose plan enables parameter
    generation, a `test-parameter` exists (created via Route A — `POST test-parameters` with
    `parent-id`, as `ParameterService` does, or the nested `tests/{testId}/test-parameters` form —
    never omitting `ref-count`, and with no two names on one test equal ignoring case), at least one `step-parameter` referencing it by the `test-parameter`'s
    own id (never the test/design-step id) round-trips its `actual-value`, and a `PUT
    test-parameters/{id}` `default-value` write reads back (⚠️ wrapped in `<html><body>` in probe 9,
    unwrapped in probe 41 — compare the text content, not the markup). *(Corrected 2026-11-30: a
    clause requiring `ref-count` to equal the number of `step-parameters` created against the
    parameter was removed. Probe 9 contradicts it: the parameter read `ref-count=1` right after a
    design-step token registered it, and still `1` after a step-parameter was created against it
    (`tests/fixtures/write-probe/r4b-test-parameter-final.json`). That fits `ref-count` counting
    step-text token references (probes 9.4, 41) rather than step-parameters; the mechanism is
    UNVERIFIED. `ref-count` is NOT asserted; the step-parameter assertion is the
    `actual-value` round trip above.)* *(Rewritten 2026-12-01 per probe 44: a step-parameter on a
    **token-free** step against a Route-A parameter commits in AlmEntityBody's canonical order and reads
    back, and the parameter's `ref-count` **stays 0** and the step's `has-params` stays `N` — so
    `ref-count` counts token references, not step-parameters, and is not asserted. ⚠️ ALM stores a
    **second** step-parameter for the same (parameter, step) pair, so "at least one" is "exactly one" in
    the generator, by construction. P4a does not write `default-value` on create (UNVERIFIED there);
    the `PUT` clause applies to P5. Verified live by S7 run 475524: 8 step-parameters, every
    `actual-value` read back.)*
