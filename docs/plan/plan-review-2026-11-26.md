# Plan review — 2026-11-26

A full read of the plan set against what the code and the probe log now say: `implementation-plan.md`,
`architecture.md`, `risks-and-open-questions.md`, `test-strategy.md`, `data-generator-spec.md`,
`_lead-decision-brief.md`, and ADRs 0001–0005. The user asked for it because the set was drafted by
an earlier, less capable model.

> **Outcome (2026-11-26, same day).** The user decided: deploy on one Windows server on the office LAN
> for the whole office, one shared API key, dev/qa/test ALM instance, no Alt-ALM login — so §1's
> "bind to 127.0.0.1" and "auth as a prerequisite" are **withdrawn**, and only the Origin check survives
> (as plan item D1). The user delegated the generator call: P4 is split, and P4a starts after D1. §2,
> §3 and §4 were applied in place across the plan set, ADRs 0001/0004/0005 got dated addenda, and the
> register gained R22–R24 and Q49. ⚠️ One finding §4 did not anticipate: `AlmQuery.quoteIfNeeded`'s
> javadoc says it quotes grammar keywords, but the code quotes only values containing whitespace (Q47).

**Verdict.** The *decisions* hold up: BFF-only (ADR 0001, now probe-proven), Java/Spring (0002),
OTA isolated in a sidecar (0003), one service-account key (0004) and metadata-driven rendering (0005)
are all still right, and the code follows them. What has decayed is the **factual layer** underneath.
About fifteen statements a reader would act on are now wrong — several in the direction that would
make an implementer build the wrong thing. There is also **one real security gap the plan never
schedules**, and it is more urgent than any slice in P2.

---

## 1. Fix first — the BFF is an unauthenticated write proxy on every interface

Verified against the running code, not inferred from the plan:

- `application.properties` sets no `server.address`, so Spring binds **all interfaces** — observed
  listening on `::` port 8080 during this session. There is no Spring Security, no auth filter and no
  Origin check anywhere in `bff/`.
- Since 2026-08-18 every enrolled project is **writable** — 9 of 9, 8 of them other teams' live
  projects (CLAUDE.md). So anyone who can reach port 8080 can create, edit and delete their records.
  Whether Windows Firewall blocks inbound `java` on this machine was not checked — treat it as open.
- ⚠️ **A browser is enough; no network access needed.** `POST /api/records/{c}/{id}/attachments` takes
  `multipart/form-data`, which is a CORS "simple" request: a page on any website, open while the BFF
  runs, can make the browser submit a file upload into any enrolled project. No preflight is sent and
  nothing checks `Origin`. The JSON write routes are not exposed this way (`application/json` forces a
  preflight, which fails with no CORS configuration), and `DELETE` needs one too. This vector is reasoned
  from the code, not demonstrated — the settling experiment is a sandbox-only cross-origin form post.

**Why the plan missed it.** ADR 0004 promises "its own, independent app-level user model" and every
diagram shows "app-level auth (cookie/JWT)", but **no phase schedules it** — not P0–P6, not the
deferred map. It was safe-by-accident while writes were sandbox-only; the 2026-08-18 lift removed the
accident and nothing replaced it.

**Recommended, smallest first:**
1. `server.address=127.0.0.1` — one line, closes the network half today.
2. Refuse write requests whose `Origin`/`Sec-Fetch-Site` is not the app's own origin (a small filter,
   covers the upload vector and any future simple-request route). Add a test that a cross-site
   multipart POST is rejected.
3. Put "Alt-ALM's own authentication" into the plan as a named prerequisite for **any** non-local
   deployment (Q42), so it cannot be skipped again by the hosting decision.

## 2. Statements in the plan that are now wrong

Each would mislead someone who trusted it. Grouped by the decision they undermine.

### 2a. Bulk writes — assumed everywhere, refuted by probe 29

Probe 29: this server has **no bulk write endpoint** (multi-entity JSON 500s, `<Entities>` 400s). The
plan only corrected this in P2's #106 bullet. Still assuming bulk:

- Brief D1/D7, ADR 0001 Decision, `architecture.md` §2.2 hazard table and §4.1 taxonomy ("per-item
  result table" for `bulk-operation-failed`).
- `test-strategy.md` §3 (fixture test for `BulkEntry[]` parsing) and §4 **contract test #7** — a test
  of an API the server does not expose.
- ⚠️ `data-generator-spec.md` §3 and §8 — the generator's whole level-by-level execution model is
  written around same-level bulk batches and 409 per-item recovery. It needs re-writing as a
  per-row loop with per-row verification, which also changes its throughput assumptions.

### 2b. Tree roots — the wrong rule is still the normative one in three places

Probe 15/16 replaced `{parent-id[0]}` with "`{parent-id[-1]}` first, then `{parent-id[0]}`", because
the old rule silently returns **Recycle Bin** for test-set folders. The implementation plan and the
risk register were corrected; these were not:

- **ADR 0005's Decision** ("Roots are discovered at runtime, via `?query={parent-id[0]}`") — an
  *accepted ADR* stating the rule that fails.
- `architecture.md` §2.2 metadata service; brief D5.
- `data-generator-spec.md` §4 DAG and §9 ("MUST run `release-folders?query={parent-id[0]}`") — the
  release-folder root is not UNVERIFIED any more either (id 1, probe 15).

### 2c. The validation layer — documents describe the one that was deliberately not built

`architecture.md` §2.2, ADR 0004 Decision, ADR 0005 Consequences, brief D4 and risk R13 all say the
BFF enforces **Required / Editable / List membership**. `AlmWriteValidator` deliberately enforces none
of them (probe 9: `ref-count` is `required:false, editable:false` and the create fails without it),
and the plan's own P2 exit criterion was withdrawn for exactly that reason. Three ADR-level documents
still specify the validator that would refuse writes ALM accepts.

### 2d. Write access — "production is read-only" is stated as an invariant

`architecture.md` §1 ("production targets are read-only unless a human has explicitly flipped it",
a per-target `sandbox:` flag) and `implementation-plan.md` P1 ("Read-only means read-only, and it is
a code constraint") describe a control that was **removed by user decision on 2026-08-18**. No
`sandbox:` flag exists; enrolment is the only control. A reader would believe a safeguard exists
that does not — which is how §1 above went unnoticed.

### 2e. Smaller factual drift

| Where | Says | Actually |
|---|---|---|
| `architecture.md` §2.2 metadata | "manual refresh + TTL fallback" | **No TTL**, deliberately (`AlmMetadataCache` javadoc, ADR 0005) |
| `architecture.md` §2.2 session | re-login on `is-authenticated` failure | `is-authenticated` returns 200 while project calls 401 — **not a liveness check** (probe 13); keepalive is `GET site-session` |
| `architecture.md` §2.2 flags | `bptLicensed` from REST 403 vs 404 | the 403 is **structural, not a licence gate** (probe 8) — the flag's premise is wrong |
| `architecture.md` §2.3, §5; ADR 0003 Decision | sidecar owns "exactly three gaps" incl. test-parameter definition | test parameters are REST (probe 9) and **now built** (probe 41); the sidecar list is eight surfaces (ADR 0003 Addendum 3) |
| `architecture.md` §5 | "All 23 OTA-verdict features" | 29 after the NO-verdict recheck |
| Brief D6 | "step-parameters: skipped unless OTA bridge present" | plain REST since probe 9 |
| `implementation-plan.md` P2 | `ver-stamp` as a concurrency token is "UNVERIFIED, P2 must settle it" | settled: it is **not** one (probe 31), and the guard compares field values (probe 34) |
| `implementation-plan.md` P2 | attachments via octet-stream + `Slug`, `ref-subtype=0` | built as hand-built multipart (probe 40) |
| `implementation-plan.md` P1 | memo tabs "stay plain text… a P5 concern" | rich text renders, including memo images (probes 27, 37) |
| `data-generator-spec.md` §2.4, §4, §9; Q14 | defect links: only `defect`/`requirement` confirmed | `test`, `test-set`, `test-config` also created live (probe 38) |
| `data-generator-spec.md` §5 | list values via `used-lists/{id}/items` | one `used-lists` call returns all 39 lists with items inline |
| `data-generator-spec.md` §7 | requirement types `Folder(1)/Group(2)/Functional(3)/Testing(5)` | hardcoded type ids — ADR 0005 forbids it; resolve by metadata |

### 2f. The contract-test gate in every phase describes a retired rule

`implementation-plan.md`'s header, each phase's "Sandbox contract-test gate", `test-strategy.md` §4
and §6 all require "cleanup in `finally`, orphan sweep asserts zero survivors". Cleanup-by-deletion
was **retired by the user on 2026-08-20**: records are kept and attributed by `probe_state.py`'s
before/after diff, and tests assert on the delta. The generator's *own* user-facing cleanup feature
(`data-generator-spec.md` §2.6) is separate and still valid — only the test gate is stale.

## 3. Structural problems

1. **The phase map no longer describes the work.** P1 absorbed rich-text display; P2 has absorbed
   attachment upload and memo images (P5 work) and is nearly done; P5's remaining scope is the
   *editor* and the generator's rich-text strategy. Nobody reading the plan can tell what is left.
   The plan needs a short status table per phase, and P5 should shrink to what is actually left.
2. ⚠️ **The generator — half the product — is gated behind Test Lab for no technical reason.** P4
   depends on P3 only for the Fast_Run branch. The release, requirement, test/design-step/parameter
   and defect branches (and their links) have every write they need **today**, through the same write
   path the UI uses. Splitting P4 into "generator over the existing write path" (now) and "Test Lab
   branch" (after P3) would deliver the second product months earlier and would test the write path
   at volume, which nothing does yet.
3. **No security track.** See §1. Authentication, CSRF/Origin defence and the bind address belong in
   the plan as a phase gate for deployment, not as an ADR aspiration.
4. **Stale "deferred probe" map.** Release-folder root (P3) is done (probe 15); the comment-banner
   probe is recorded as impossible; the table should only list what is still open.

## 4. Register hygiene (`risks-and-open-questions.md`)

- **Duplicate ids**: two different R15s and two different R16s. Renumber the second pair (R20, R21)
  and fix references.
- **Answered but still open**: Q1 (site-session is redundant — probe 13), Q6 (release-folder root is
  id 1 — probe 15), Q14 (three more link types — probe 38), Q47 (`AlmQuery` now quotes values
  containing a grammar keyword, so `OR` in a filter value is literal — verify, then close).
- **Now testable**: Q36 (per-attachment audits) — attachments exist on sandbox requirement 217.
- **Missing**: the BFF exposure in §1; `AlmKnownRefusals` as a new class of rule (each entry is a
  claim that a 5xx committed nothing, and needs its probe); the duplicate-link 500 (probe 38) is the
  obvious next candidate for that list, since it currently "verifies" as success.

## 5. Recommended order

1. **Now**: §1 items 1–2 (bind address, Origin filter + test). Small, and they close a live exposure.
2. **One documentation pass** fixing §2 and §4 in place — the ADRs get dated addenda rather than
   silent rewrites, matching how ADR 0003 has been maintained.
3. **Replan**: phase status table; split P4 per §3.2; add the security track; shrink P5.
4. Then resume P2's remainder (risk/Analyze, bulk as a per-row loop, filter persistence) — or start
   the generator split, which is the higher-value choice if the user agrees.
