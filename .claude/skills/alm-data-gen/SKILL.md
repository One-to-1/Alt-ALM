---
name: alm-data-gen
description: Generator conventions for the ALM Faker record generator — safety checklist, field-strategy matrix, rich-text/parameter grammar, creation-order DAG, and write mechanics. Load when generating synthetic ALM data.
---

Ground truth: `docs/plan/data-generator-spec.md` (primary), `docs/research/alm-api-reference.md`
§7 (rich text), `docs/research/alm-data-model.md`, `docs/research/live-probe-log.md`. Transport
mechanics (auth, XSRF, envelope shape, query grammar, error codes) are owned by the `alm-api`
skill — reference it, don't restate it here. Entity relationships/fields are owned by
`alm-entity-model` — reference it for the DAG detail beyond what's reproduced below.

> **Corrected 2026-11-30** (P4a build plan, slice S1). This skill predated probes 15–41 and taught
> per-list lookup reads, bulk writes, hardcoded requirement-type ids, two defect-link types, the
> `{parent-id[0]}` root rule and "check Required". Each fix is marked "(corrected 2026-11-30)". Where
> this skill and `live-probe-log.md` disagree, the probe log wins.

## 1. Pre-write safety checklist — MUST, non-negotiable

1. **Dry-run is the default.** The generator MUST NOT issue any non-GET request unless invoked with
   an explicit execute flag. Dry-run MUST still perform read calls needed to resolve metadata/roots
   (non-destructive).
2. ⚠️ **Superseded 2026-12-22 (user): the generator has no project restriction of its own** - any project
   Alt-ALM may write is a target; dry-run default, the previewed digest and the row cap remain. Original rule:
   **Explicit allowlist, hard stop.** MUST refuse to write to any `(domain, project)` not present in
   an operator-maintained allowlist (outside `Secrets/`). Refusal is a hard stop before any write
   call is constructed — never a warning the operator can click through. Checked even during
   dry-run plan validation.
3. **Refusal semantics.** A refused run MUST: emit one specific error naming which check failed
   (allowlist / missing seed / plan-validation), perform zero writes, and leave no partial
   checkpoint (or mark it `REFUSED`). Refusal is a pre-flight gate, not an exception from a failed
   API call.
4. **Provenance prefix.** Every created record with a user-facing textual field (`name` on
   requirement/test/test-folder/design-step/test-parameter/test-set/test-instance/defect/release/
   release-cycle/release-folder/milestone/resource — design-step and test-parameter added, corrected
   2026-11-30) MUST be prefixed `ALTALM-GEN-<runid>`, default format
   `ALTALM-GEN-<runid>-<ENTITY>-<ordinal>` (e.g. `ALTALM-GEN-8f3a-REQ-014`). `<runid>` is
   generator-assigned, not the seed, so the same seed can be replayed under a fresh marker.
5. **Transitive provenance for nameless entities.** `req-trace`, `requirement-coverage`,
   `test-config-coverage` (auto-created side effect), `defect-link`, `step-parameter` (no `name`
   field, probe 9 — corrected 2026-11-30), `run-step`, and `run` itself
   (name is server-assigned on Fast_Run synthesis and **cannot be overridden** — verified,
   non-negotiable) have no textual field. Every FK on such a record MUST point only at
   same-run prefixed ancestors (for `run`: at a prefixed `test-instance` under a prefixed
   `test-set`).
6. **Two cleanup modes.**
   - **Manifest replay (default, precise).** Every run writes an append-only checkpoint of every
     `(entity-type, id)` created, in creation order. Cleanup deletes exactly those ids in
     **reverse** order (children before parents, e.g. `run-step` before `run`,
     `requirement-coverage` before `requirement`). MUST stop and report on the first delete that
     both returns non-2xx AND fails a verify-by-GET check.
   - **Prefix sweep (fallback, orphan recovery).** Used when no manifest exists. Query
     `{name[ALTALM-GEN*]}` (or configured prefix) against every named collection, delete in
     reverse-DAG order, then cascade to unnamed children by matching their parent-id/
     first-endpoint-id against just-deleted/about-to-delete prefixed ids.
7. **Never delete non-prefixed records.** Both cleanup modes operate only on ids from (a) a
   manifest this generator wrote, or (b) the prefix-sweep-plus-cascade rule. No "delete everything"
   mode; no free-text id list accepted for deletion.
8. **Write attribution.** All writes ride the single BFF service-account session; ALM-side
   `owner`/`detected-by`/etc. resolve to whichever seeded project user the generator's UsersList
   strategy picked — except fields the server always stamps with the calling identity regardless of
   payload (`req-trace.owner`, `defect-link.owner`), which will show the service account (a known,
   documented limitation).
9. **Secrets never logged.** MUST NOT log the service-account key/secret, session cookies, or XSRF
   token at any log level including debug. Delegated to and enforced by the `alm-api` write-safety
   layer — the generator MUST NOT construct its own HTTP calls bypassing it.

## 2. Field-type → strategy matrix

Dispatch order for every field: **skip if `System=true AND Editable=false`** (191/432 probed
fields — never write `id`, any `vc-*`, any `has-*`, `last-modified`, `Size=99999` virtual fields)
→ else dispatch by `Type`. See `alm-entity-model` §4 for the type system itself.

⚠️ *(Corrected 2026-11-30 — this used to say "check `Required`".)* Metadata `Required`/`Editable` do
**not** gate writes: `test-parameter.ref-count` is `required:false, editable:false` and the create
500s with `missing required field TP_REF_COUNT` without it (probe 9). Which fields a create sends
comes from the probe-verified per-entity recipes (`data-generator-spec.md` §4), backed by the write
client's single missing-required-field retry. `AlmWriteValidator` deliberately enforces neither flag.

| Type | Strategy | Constraints / traps |
|---|---|---|
| String | Bounded lorem-style text, length capped by `Size` (no cap needed for `-1`/`99999` — never written anyway) | Most flag-shaped Strings are read-only/system, filtered out before dispatch |
| Memo | Full rich-text block, §3 below | Uniformly `Size=-1`; complete `<html><body>…</body></html>` document, not a fragment |
| Number | Integer/decimal in a plan-configured range; FK-shaped Number fields (e.g. `requirement-id` on `requirement-coverage`) pull from the manifest of already-created ids, never randomly | `run.cycle-id` is typed String despite looking numeric — send as a JSON string in every field regardless of declared type (whole envelope is string-typed anyway) |
| Date | `yyyy-MM-dd`, sampled from a plan-configured window | Release-cycle dates MUST be sampled inside the parent release's `start-date`/`end-date` — server-enforced 500 otherwise. Timezone rule UNVERIFIED, treat as server-local |
| DateTime | `yyyy-MM-dd HH:mm:ss` | Same format/timezone caveats as Date |
| LookupList | Fetch valid values for the field's `listId` at runtime — **one** `GET customization/used-lists` returns every list with its items inline (39 lists / 125 items on the sandbox, 2026-08-20; corrected 2026-11-30 from a per-list `used-lists/{id}/items` read). NOT the unrelated `list-items` collection. Weighted-random pick per §6 | List ids are per-instance — never hardcode. Casing is mixed within one object (PascalCase list, lowerCamel items). An empty list or `listId == 0` → leave the field unset, never invent a value. `test-set.parent-id`/`test-set-folder.parent-id` are typed LookupList despite being tree-parent refs; still write the target folder id as the value |
| UsersList | Pick from the pool seeded by the pre-run **user-seeding step** (`POST /qcbin/v2/sa/api/site-users` then `POST .../projects/{p}/users`, both reachable under Customer Admin role) | Sandbox has only **1** project user by default. Without seeding, all 77 UsersList fields across 11 entities degenerate to that single value — user-seeding MUST run before any plan expecting `count > 1` unique users |
| Reference | FK pull from the manifest of already-created ids of the referenced type, honoring DAG level ordering | Only 2 fields in the whole model are multivalue — `requirement.target-rel`/`target-rcyc`, both Reference. *(Corrected 2026-11-30, was "write path UNVERIFIED".)* Write grammar verified (probe 33): one `values` entry per id; comma-joined is a 500; through Alt-ALM's record API an empty array clears. Off by default behind `targetRelCycle` |

**UDF handling**: `user-NN` fields are discovered from the same metadata call and carry a normal
`Type` — the dispatch table applies unmodified, no UDF-specific code path.

## 3. Rich-text block grammar

Memo fields are generated as **complete HTML documents**, never a bare fragment. Verified sanitizer
behavior on the sandbox (deployment-specific `sanitizer-whitelist.xml` — treat as the target grammar):

**Survives intact**: `<font color>`, inline `style=`, `href` on `<a>`, `<table>`/`<tr>`/`<td>`
(gains an implicit `<tbody>` wrapper — expected, not a bug), already-double-escaped entity text
(preserved literally). Inline tags (`<b>`, `<i>`, `<u>`, `<font>`, `<a>`, `<span>`) are not
reformatted; block tags get whitespace/pretty-print normalization inserted around them.

**Stripped**: `<script>…</script>` removed entirely. A bare filename or relative-path `<img src>`
loses only its `src` attribute (tag survives, attribute silently dropped) — never emit a relative
`img src`.

**UNVERIFIED, do not rely on**: bare top-level `<style>` blocks, inline event-handler attributes.

**Round-trip validation MUST compare canonicalized HTML, never raw bytes** — implicit `<tbody>`
insertion and whitespace re-pretty-printing are expected outcomes, not failures.

**`has-rich-content` auto-flips N→Y on write.**

## 4. Parameter tokens

A raw `<<<name>>>` token in a design-step's `description`/`expected` is parsed by the sanitizer as
a malformed tag and collapses to `<<>>`, destroying the parameter name. **HTML-entity-pre-encode
the angle brackets** — send `&lt;&lt;&lt;name&gt;&gt;&gt;` — which survives round-trip intact and
still flips `has-params="Y"`.

**General rule, not just for parameters**: entity-encode literal `<`/`>` in any free text the
generator did not itself construct as valid, whitelisted markup, to avoid the same malformed-tag
collapse on arbitrary generated content.

**Parameters are now generatable end-to-end (Probe 9) — this was previously a hard gap, now closed.**
Two entities: `test-parameter` (physical `TP_*`) *defines* a parameter on a test; `step-parameter`
(physical `SP_*`) *records a value* against an already-defined one. **Use Route A, not the token
above, as the authoritative creation path**: `POST tests/{testId}/test-parameters` with `name` +
`ref-count` (never omit `ref-count` — metadata says `editable:false, required:false` but omitting it
500s with `"missing required field TP_REF_COUNT"`, see `alm-api` skill hazard #5). Route A is
deterministic and doesn't depend on sanitizer/text-parsing, unlike the `<<<token>>>` above (Route B).
*(Corrected 2026-11-30.)* **P4a emits no token** — design-steps carry plain HTML text; the token is
deferred to P5 with the rest of rich-text authoring (`implementation-plan.md` P4), and even then it is
never the source of truth for manifest/provenance tracking. Per-step values: `POST step-parameters`
with `used-by-owner-type` (`design-step` or `test`), `used-by-owner-id` = that design-step or test,
`parent-id` = the Route A `test-parameter`'s id (**not** the test/design-step id — this was the shape
bug behind the old "no REST path" belief), and `actual-value` (Memo) — the four fields probe 9.5's
201 body carried. ⚠️ That 201 was against a token-registered parameter; against a Route-A-only one it
is UNVERIFIED until probe 44, so step-parameters are "pending probe" in P4a. A duplicate parameter
name on one test (case-insensitive) is a 500 that commits nothing; `AlmKnownRefusals` maps its
`Duplicate Test Parameter: ` title to `REJECTED` (probe 41). Default
values: `PUT test-parameters/{id}` with `default-value` (Memo, same sanitizer rules as any other
memo field) — REST can do this where OTA cannot.

## 5. Embedded images

Two confirmed, REST-only paths (plan toggle `richText.embeddedImages`, default off):

1. Upload via `application/octet-stream` + `Slug: <filename>` (`ref-subtype=0`), then reference it
   with an **absolute REST attachment URL** in `<img src>`.
2. Hand-built `multipart/form-data` with `ref-subtype=1` (explicit boundary, CRLF discipline, text
   parts first, `file` part **last**, `Content-Type: image/png` on the file part — verified working
   3/3 sessions; PowerShell's `-Form` constructor is a known-bad client for this, integration-test
   whatever HTTP client the BFF actually uses), then reference it via that same absolute URL or a
   `data:` URI.

Both `src` forms (absolute REST URL, `data:` URI) are confirmed to survive intact. A bare filename
or relative path silently drops the `src` attribute — never generate one.

## 6. Creation order + distribution defaults

Execution levels (each level's writes MUST complete/verify before the next begins, and a row left
unresolved `UNKNOWN` halts the run — writes are one row per request, see §7; corrected 2026-11-30
from "bulk is non-transactional"): `[release-folder]` → `[release]` → `[release-cycle, milestone]`
(parallel with) `[requirement]` and `[test-folder]` → `[req-trace]` and `[test]` →
`[design-step, test-parameter]` (parallel — test-parameter does not depend on design-step) →
`[step-parameter]` (needs the owning `test-parameter` id; may reference either a `design-step` or the
`test`) and `[requirement-coverage]` (needs both requirement and test levels done) →
`[test-set-folder]` → `[test-set]` → `[test-instance]` → `[run via Fast_Run PUT]` → `[defect]` →
`[defect-link]`.

Releases/milestones, requirements, and the test tree are **independent parallel branches** — they
only join at `requirement-coverage` and the optional (off by default) `target-rel`/`target-rcyc`. Nothing in the
verified model requires releases to exist before requirements or tests. See `alm-entity-model` §5
for the full annotated DAG diagram.

**Placement and link traps** *(added 2026-11-30)*:

- **Tree roots are discovered, never hardcoded.** Query `{parent-id[-1]}` first, fall back to
  `{parent-id[0]}` (probe 15). `{parent-id[0]}` alone returns nothing for `release-folders` and
  silently returns **Recycle Bin** for `test-set-folders`.
- **Tests cannot be created in the root test folder** — `500 "Test can't be created in the root
  subject folder"` (probe 38). The root accepts folders, not tests: create a test-folder first.
  Likewise a requirement's root `parent-id` of `-1` is a sentinel, not a row (probe 27).
- **Milestones are parented under a release** (`parent-id` = `MS_RELEASE_ID`) and need `name`,
  `start-date`, `end-date` (`MS_DUE_DATE`) — probe 5. Pending probe 43 for P4a.
- **Coverage writes always answer 5xx and commit** on this deployment (probes 38, 39): the write
  client reports `UNKNOWN`, and the caller's finder verifies it (`verified: true`). Treat a verified
  `UNKNOWN` as a settled row, never as a failure — every coverage row costs at least two requests.
- **Duplicate links are a 500 that commits nothing** in all three link collections (`req-traces`,
  `requirement-coverages`, `defect-links`, probe 38), and verification then finds the **pre-existing**
  row and reports it as this write's success. They are not on `AlmKnownRefusals`. The plan resolver
  MUST never emit a duplicate link tuple.

**Distribution defaults — design defaults, NOT API facts, all tunable per-plan:**

| Knob | Default | Notes |
|---|---|---|
| Requirement tree depth | 3–4 levels | Root nodes type Folder/Group; leaves type Functional/Testing for coverage eligibility. *(Corrected 2026-11-30.)* The plan names types by **name**; their `type-id`s are discovered at runtime from `customization/entities/requirement/types` — the ids written here before were the sandbox's and are per-project customization (ADR 0005). A type the project lacks is a plan-validation refusal |
| Requirement tree fanout | 2–6 per non-leaf, right-skewed | Avoids uniformly-bushy trees |
| Test-folder depth/fanout | 2–3 levels, 3–8 tests/leaf | "module → sub-feature → tests" shape |
| Requirement coverage density | 60–80% of eligible requirements covered | Remainder intentionally uncovered — realistic gap for coverage-report testing |
| Cross-requirement trace density | 5–15% of same-subtree pairs | Directed, cycles allowed (real data has them too) |
| Defect status mix | New 40 / Open 25 / Fixed 15 / Closed 15 / Rejected 5 | REST bypasses workflow scripts by default — generator must synthesize the mix itself |
| Defect severity mix | 1-Low 30 / 2-Med 35 / 3-High 20 / 4-Crit 10 / 5-Urgent 5 | Literal list strings fetched at runtime, weights only |
| Run pass/fail mix | Passed 65 / Failed 20 / No Run 10 / Blocked 5 | Set via `PUT test-instances/{id}.status` (Fast_Run synthesis) or a follow-up status PUT |
| Defect-link density | 5–10% of defects linked | ~50/30/20 defect↔defect / defect↔requirement / defect↔test. *(Corrected 2026-11-30 — was "the only 2 confirmed values".)* Five `second-endpoint-type` values are verified: `defect`, `requirement`, `test`, `test-set`, `test-config` (probe 38). P4a creates no test-sets or test-configs, so those two default to 0 |

## 7. Write mechanics (delegated to `alm-api`)

The generator is a **caller**, not a reimplementer, of the write-safety layer:

- **Field order**: the layer owns deterministic `Fields` array ordering (wrong order → opaque
  500s). The generator supplies values, not serialization order.
- **5xx = unknown outcome, never "failed"**: an HTTP 5xx on write requires verify-by-GET before any
  retry (a real leftover row was found this way in probing). The write client does not know row
  identity, so the **caller** passes a finder to `AlmWriteClient.verify`; a finder that throws leaves
  the result `UNKNOWN` and unresolved (corrected 2026-11-30). Prefixed names make the verify query
  exact (`{name["ALTALM-GEN-<runid>-REQ-014"]}`); for unnamed join entities, dedup by the FK tuple
  (e.g. `from-req-id`+`to-req-id`).
- **Known refusals**: `AlmKnownRefusals` maps a 500 to `REJECTED` only with a probe that re-read the
  collection. Today it holds one entry: `Duplicate Test Parameter: ` (probe 41). Duplicate links are
  **not** on it (see §6).
- **One row per request — no bulk** *(corrected 2026-11-30; replaces "bulk caps")*. Writes are
  single-entity only: a multi-entity JSON body is parsed as one entity and 500s, the XML `<Entities>`
  wrapper is refused 400, and nothing commits (probe 29). The generator writes one row per request,
  settles its outcome, flushes the manifest, then moves on. A `REJECTED` row is marked `FAILED`
  (dependants skipped or the run stopped, per plan); an unresolved `UNKNOWN` always stops the run —
  never proceed with manifest gaps.
- **Paging**: default page size 100, capped at 2000 — cleanup/prefix-sweep and verify queries
  MUST page through full result sets.

See `alm-api` skill for the concrete envelope shapes, error-code table, and paging parameters.

## 8. Deferred / blocked features

| Feature | Status | MVP treatment |
|---|---|---|
| ~~`step-parameters` (parameter *definition*) — REST-unreachable, every create shape returns 500~~ | **RETRACTED (Probe 9) — CLOSED, not deferred.** A missed `test-parameters` collection defines the object directly; the failure was a `parent-id` shape bug. See §4 | Generator authors `test-parameter`/`step-parameter` as ordinary DAG nodes (§6), no capability flag, no OTA dependency |
| BPT (Business Process Testing) | License-gated: `components` → 403, `business-components` → 404 | Out of scope for MVP entirely |
| Mail (`{id}/mail` POST) | Body shape undocumented — 3 JSON + 1 XML shapes all failed | Not attempted |
| `target-rel`/`target-rcyc` | **Verified on the requirement's own multivalue fields (probe 33; corrected 2026-11-30)** — one `values` entry per id. The separate `requirement-target-*` collections remain unprobed and unused | Optional post-create `PUT`, behind the `targetRelCycle` flag (default off) |
| `test-config` direct create | UNVERIFIED — never probed | Generator never POSTs `test-configs` directly; relies on the implicit default config every test carries |
| ~~`release-folder` root — UNVERIFIED~~ | **CLOSED (probe 15; corrected 2026-11-30).** Root is id 1 `Releases`, parent `-1`, on the sandbox; `{parent-id[0]}` returns *nothing* for this tree | Discover it with `{parent-id[-1]}` first, then `{parent-id[0]}`, like every tree (§6). Never hardcode id 1 |
| `run-step` independent CRUD | Only Fast_Run auto-copy confirmed | Never attempted standalone; run-steps only appear via synthesis, then may be PUT for status per §6's mix |
| `defect-links` beyond the verified five | `defect`, `requirement`, `test`, `test-set`, `test-config` create (probe 38); `test-instance`, `run`, `run-step` UNVERIFIED (the sandbox had none) | Generator restricts to the five verified types (corrected 2026-11-30 from two). Which endpoint is "first" depends on the side linked from — build bodies through the relation-derived link shape, not by hand |
| Direct `POST runs` | Definitively FAILS (8 attempts, 2 distinct 500 modes) — closed door, not open | Generator exclusively uses `PUT test-instances/{id}.status`; direct POST never attempted, not even as fallback |

## See also

- `alm-entity-model` skill — full entity catalog, field types, DAG, naming traps.
- `alm-api` skill — auth, envelopes, error codes, query grammar, paging (no bulk writes exist here, probe 29).
- `docs/plan/data-generator-spec.md` — full spec, acceptance criteria (§10), run model (§3).
- `docs/research/live-probe-log.md` — Probe 6 (Fast_Run synthesis, run-step auto-copy, multipart upload).
