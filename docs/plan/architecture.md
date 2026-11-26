# Alt-ALM — Architecture

Status: Draft, lead-decision-bound. **Corrected 2026-11-26** against the code and probe log
(`plan-review-2026-11-26.md` §2) and updated for the office-LAN deployment decision (§1 Deployment);
each correction is marked in place. Elaborates decisions D1–D7 in
[`_lead-decision-brief.md`](_lead-decision-brief.md); does not overturn them. Every load-bearing claim
cites `docs/research/alm-api-reference.md` (api-ref) or `docs/research/alm-data-model.md` (data-model)
by section; `UNVERIFIED` items are labelled, never assumed. Constraints carried from `CLAUDE.md`:
documented REST (+ OTA/COM as an allowed fallback) only, undocumented endpoints go to the risk
register not the implementation, `Secrets/` is never read into a document or logged, unverified
claims stay labelled. ⚠️ *Corrected 2026-11-26 (plan review):* this header used to say "writes are
sandbox-only behind an allowlist". That rule was **lifted by the user on 2026-08-18** — Alt-ALM may
write to any **enrolled** project, and enrolment is the only control (§1 Targets). Probe scripts still
write to the sandbox only, and the generator still refuses any target not on its own allowlist.

---

## 1. System overview

Alt-ALM is a **backend-for-frontend (BFF) architecture** (D1). A browser cannot call `/qcbin` directly:
ALM's session model is cookie-based (`LWSSO_COOKIE_KEY`, `QCSession`, `XSRF-TOKEN`, `ALM_USER`,
`JSESSIONID`, all set in one step by `POST oauth2/login` — api-ref §2.1) with mandatory
`X-XSRF-TOKEN` header echo on every non-GET call (api-ref §2.2, 401-verified) and no CORS story for a
third-party origin. The only workable shape is a server that owns the ALM session and exposes its own
clean JSON API to the SPA.

```
┌─────────────┐        HTTP(S), Alt-ALM's own JSON API — no app-level login (§1 Deployment)
│   Browser    │ ───────────────────────────────────────────────────┐
│  React+TS    │                                                     │
│     SPA      │ ◄───────────────────────────────────────────────────┘
└─────────────┘
                                                                       ▼
                                                        ┌───────────────────────────┐
                                                        │      Alt-ALM BFF          │
                                                        │  Java 25 / Spring Boot 4   │
                                                        │  single deployable JAR     │
                                                        │                            │
                                                        │  session mgr │ metadata svc│
                                                        │  write-safety│ query xlate │
                                                        │  validation  │ generator   │
                                                        │  capability flags          │
                                                        └──────────────┬─────────────┘
                                     internal HTTP, localhost/LAN only │      │
                        ┌────────────────────────────────────────────┘      │ HTTPS, cookie session
                        ▼                                                   ▼
        ┌───────────────────────────────┐                    ┌───────────────────────────────┐
        │   OTA Bridge (optional)        │                    │   ALM / Quality Center         │
        │   Windows service, COM/OTA      │                    │   /qcbin  REST  (Core +        │
        │   .NET or Python+pywin32        │                    │   Deprecated + v2 + SA)         │
        │   tdconnect.exe-backed          │                    │   sandbox OR production target  │
        └───────────────────────────────┘                    └───────────────────────────────┘
                        ▲
                        │ present only where a REST gap is verified genuine (D3)
                        │ BPT components · similar-defects · + ADR 0003 Add. 3 surfaces
                        │ (step-parameters left this list — plain REST since probe 9)

        ┌───────────────────────────────┐
        │  Secrets/ (git-ignored)        │   read by BFF process only, at startup / per-call;
        │  ALM_API_credentials.json      │   never logged, never echoed, never forwarded to SPA
        └───────────────────────────────┘
```

**Targets.** The BFF is configured with one or more enrolled ALM domain/project targets
(`alt-alm.alm.readable-projects`). ⚠️ *Corrected 2026-11-26 (plan review):* this paragraph used to
describe a per-target `sandbox: true|false` flag and "production targets are read-only unless a human
has explicitly flipped it". **No such flag exists**, and the read-only rule was **lifted by the user on
2026-08-18** (confirmed 2026-08-19: every enrolled project is readable *and* writable). `AlmAccessPolicy`
permits writes to any enrolled project, so **enrolment is the only control** — the SPA's Edit button is
gated on exactly that. Two separate guards remain: `ApiIsReadOnlyTest` fails the build if a write
mapping can bypass `AlmWriteClient`, and the generator (D6) refuses any target not on its **own**
explicit allowlist, independent of enrolment.

**Deployment (2026-11-26, user decision).** Alt-ALM runs on **one Windows server on the office LAN**,
used by the whole office, as a Windows service. It holds **one shared API key** (the "PAT"); the ALM
target is a **dev/qa/test instance**. There is **no per-user ALM identity and no Alt-ALM login** — the
user accepted this explicitly. Accepted consequences, stated so nobody mistakes them for oversights:

- every ALM change is attributed to the single API user (ALM history cannot say which person made it);
- anyone who can reach the server on the LAN can read and write every enrolled project;
- enrolment stays the only control over *what* can be written.

The BFF therefore **listens on the LAN**, not on `127.0.0.1`. One thing the LAN decision does not cover
is an **outside website** using an office browser as its proxy: the multipart attachment upload is a
CORS "simple" request, so any page open in a browser on the LAN could submit it without a preflight
(reasoned from the code, not demonstrated — `plan-review-2026-11-26.md` §1). Hence deployment-track
item **D1: refuse write requests whose `Origin`/`Sec-Fetch-Site` is not Alt-ALM's own origin**, with a
test that a cross-site multipart POST is rejected. An app-level user model (ADR 0004) is **not part of
this deployment**; it stays the documented option if Alt-ALM ever leaves the LAN or the ALM instance
stops being dev/qa/test.

**Deployment shape** (detail in §4.4): SPA static assets + BFF ship as one Spring Boot JAR (embedded
Tomcat serves both the API and the built SPA bundle). The OTA bridge, when present, is a separate
Windows service — it cannot run where the BFF runs unless the BFF's own host is Windows, because COM
interop is Windows-only (ADR 0003).

---

## 2. Component breakdown

### 2.1 SPA (React + TypeScript)

Renders forms, grids, and filters entirely from runtime metadata fetched through the BFF — never from
a hardcoded field schema (D5, ADR 0005). One field-renderer registry keyed on the 8 ALM field types
(`String`, `Memo`, `Number`, `Date`, `DateTime`, `LookupList`, `UsersList`, `Reference` — api-ref §8,
data-model §4). No Boolean type exists in ALM; Y/N semantics render through the `LookupList`
renderer bound to list-id 1 (api-ref §8). UDFs (`user-NN` physical names) carry no special-cased
renderer — they arrive through the same `customization/entities/{e}/fields` shape as system fields and
render automatically (api-ref §6.8).

### 2.2 BFF (Java 25 LTS, Spring Boot 4.x)

**ALM session manager.** Owns one pooled session per configured target, built from the service-account
API key in `Secrets/` (D4). Responsibilities: `oauth2/login` handshake (api-ref §2.1), keepalive via
`GET`/`PUT site-session` before `REST_SESSION_MAX_IDLE_TIME` (default 60 min, api-ref §2.2) elapses,
XSRF header injection (the `XSRF-TOKEN` cookie value echoed as `X-XSRF-TOKEN` on every non-GET —
api-ref §2.2, 401-verified), and session-loss recovery (re-login on `qccore.session-has-expired` or a
failed `GET site-session` keepalive). ⚠️ *Corrected 2026-11-26 (plan review):* this used to name
`GET /qcbin/v2/rest/is-authenticated` as the liveness check. It is **not one** — it returns 200 while
every project call returns 401 (probe 13); the liveness signal is the `GET site-session` keepalive.
Logout is two calls, both needing XSRF (`DELETE site-session`, then `POST authentication-point/logout`,
best-effort — probe 13). Sits behind an interface so a future per-user-API-key mode can slot in without
a redesign (D4, ADR 0004) — not planned for the office-LAN deployment (§1 Deployment).

**Metadata service.** Fetches `customization/entities/{entity}/fields`, `.../types`,
`used-lists`, and `customization/users` per project, caches with **explicit invalidation only** —
project-scoped, single-flight, a failed load not cached. ⚠️ *Corrected 2026-11-26 (plan review):* this
used to say "manual refresh + TTL fallback". There is **no TTL**, deliberately (`AlmMetadataCache`,
ADR 0005): an operator lever, not luck. One `GET customization/used-lists` returns all lists **with
their items inline** (39 lists / 125 items on the sandbox, 2026-08-20) — no per-list fetch.
Discovers tree roots at runtime rather than hardcoding them. ⚠️ *Corrected 2026-11-26 (plan review):*
the rule is **`{parent-id[-1]}` first, falling back to `{parent-id[0]}`** (probe 15). The earlier
`?query={parent-id[0]}` rule resolves only 2 of 6 trees and for `test-set-folders` silently returns
**Recycle Bin** — HTTP 200, one row, indistinguishable from correct. All six roots are verified on the
sandbox, including the release-folder root (id 1 "Releases", probe 15) that this section used to list as
`UNVERIFIED`. The user-supplied defaults (requirement root id 0, test-folder root id 2 "Subject",
test-set root id 0 "Root") remain a **sanity check**, not a hardcoded fallback — roots are
project-specific. List-Ids are instance-specific and must never be hardcoded either (api-ref §6.8).

**Write-safety client** (D7 — the single implementation every write, UI- or generator-originated,
flows through). Enumerated hazards, each with its probe citation:

| Hazard | Enforcement | Citation |
|---|---|---|
| `Fields` array JSON member order affects server behaviour (wrong order → NPE-style 500s on otherwise-identical data) | Serialize every entity write with a fixed, deterministic field order (name → relational ids → type/subtype fields last); never rely on map/dict iteration order | api-ref §3.2 |
| HTTP 5xx on a write is not proof the row wasn't committed (one 500 silently committed a row, found via `father-name` cross-reference) | Every 5xx write response is "unknown outcome" — verify by GET/query before any retry; retries are dedup-checked, never blind. **One evidence-gated exception (added 2026-11-26):** `AlmKnownRefusals` maps a 5xx whose error title matches a listed pattern to `REJECTED`. Each entry is a claim that a 5xx committed nothing and must cite a probe that re-read the collection; the only entry is `^Duplicate Test Parameter: ` (probe 41) | api-ref §3.3; probe 41 |
| XSRF header missing → 401, but the gate runs pre-business-logic so there is no silent-commit risk on that specific failure | Inject `X-XSRF-TOKEN` on every non-GET automatically; treat this 401 shape as retryable-after-refresh, not fatal | api-ref §2.2 |
| ~~Bulk POST/PUT is non-transactional; 409 = partial failure with a per-item `BulkEntry` body~~ ⚠️ *Corrected 2026-11-26 (plan review):* **this server has no bulk write endpoint** — a multi-entity JSON body is parsed as one entity and 500s, the XML `<Entities>` wrapper is refused 400 (probe 29). Writes are **single-entity only** | Every multi-record operation (UI bulk update, generator batches) is a **per-row loop**, each row with its own outcome and its own 5xx verification. Do not design against a batch endpoint | probe 29 (supersedes api-ref §4.5 for this server) |
| `page-size` silently caps at 2000 on Core (`REST_API_MAX_PAGE_SIZE`); Deprecated throws instead | Cap client-requested page sizes below 2000 and detect silent truncation by comparing returned count to `TotalResults` | api-ref §4.4 |
| Roots and List-Ids are project-specific | Never hardcode; always resolve through the metadata service's runtime discovery | api-ref §6.1, §6.8; data-model §2.1 |
| Multipart body construction is a library-specific compatibility risk (a PowerShell `-Form`-built body was rejected server-side; a hand-built body with explicit boundary/CRLF discipline and `file` part last succeeded 3/3) | Whatever HTTP client Java uses for multipart, integration-test it against the real server before relying on it in the generator's image-upload path. **Done 2026-11-26:** `AlmWriteClient.upload` hand-builds the body, file part last, verified live (probe 40) | api-ref §6.6, data-model §6, probe 40 |
| Design-step parameter tokens (`<<<name>>>`) are destroyed by the rich-text sanitizer unless HTML-entity-pre-encoded | Rich-text writer HTML-entity-encodes literal `<`/`>` in any free-text content it did not itself construct as valid markup | api-ref §6.4, data-model §6 |
| Release-cycle dates outside the parent release's window are rejected server-side | Validate cycle dates client-side against the parent release before sending, to fail fast with a clearer message than the server's | api-ref §6.7, data-model §6 |
| Direct `POST runs` is a dead end (8/8 failed across two rounds) | Route all run creation through Fast_Run synthesis (`PUT test-instances/{id}` status) — never attempt direct run POST in product code | data-model §2.9, §6 |

**Query translation layer.** Maps Alt-ALM's own filter/sort UI model onto Core query grammar
(`?query={field[condition];field[condition]}`, api-ref §4.1) and documents its limits to the SPA rather
than hiding them:

- **AND-only between fields** — the grammar has no cross-field OR; a filter UI that lets a user
  combine fields with OR must issue multiple requests and merge client-side, or must disable the
  combinator (api-ref §4.1).
- **No documented null-test syntax** in Core (`UNVERIFIED`, api-ref §4.1) — "is empty" filters are not
  translatable to a single query clause today; the layer must reject or special-case them rather than
  emit a clause that silently returns wrong results.
- **No documented escaping rule** for delimiter characters (`'`, `"`, `;`, `[`, `]`, `(`, `)`, `,`) in
  literals (`UNVERIFIED`, api-ref §4.1) — free-text filter values (and generator-produced names/content
  containing these characters) are a real correctness risk; the layer must be conservative (reject or
  quote-and-flag) until this is settled by a live probe, not assume any particular escaping works.
- Cross-filters require a unique relation alias per entity type in one query — reusing an alias
  produces silently wrong results, not an error (api-ref §4.2); the query builder must track alias
  uniqueness itself since the server won't catch a violation.

**Validation layer.** REST writes bypass workflow-script validation by default
(`CLIENT_TYPES_BYPASS_REST_WF`, api-ref §6.8, "advanced project scripts apply to Web Client only" unless
the site param is changed) — Alt-ALM gets free status-setting but **no server-side auto-population of
derived values**. ⚠️ *Corrected 2026-11-26 (plan review):* this section used to specify a validator
enforcing **Required / Editable / List** bindings. The one that was built (`AlmWriteValidator`)
deliberately enforces only what metadata states *and behaviour confirms*, because metadata does not
fully describe writes — probe 9's `test-parameter.ref-count` is `required:false, editable:false` and
the create still fails without it. A validator enforcing those flags would refuse writes ALM accepts,
and the failure would look like an ALM limitation.

- **Enforced:** unknown, virtual and server-owned fields; date and datetime grammar; declared size;
  the memo-is-HTML trap; `supportsMultivalue` (the one flag enforced, checked against behaviour in
  probe 33); **lookup-list membership**, softened — an unreadable list set, an empty list, or
  `listId == 0` validates nothing ("when the evidence is absent, let ALM decide").
- **Not enforced, on purpose:** required-on-create, `editable`, and whether a reference or user
  target exists. Decimal Numbers are accepted because integer-ness is `UNVERIFIED`.

It is explicitly **not** a reimplementation of arbitrary VBScript business logic — that is out of reach
by design (§5) — and, being the only validation there is, it is necessarily incomplete.

**Generator engine.** DAG-ordered creation, dry-run by default, allowlist-gated writes, seedable PRNG
(D6), writing **one record at a time through `AlmWriteClient`** (no bulk endpoint, probe 29). Split
2026-11-26: **P4a** (generator over the existing write path — releases, requirements, tests,
design-steps, parameters, defects and their links) starts next; **P4b** (the Test Lab branch:
test-sets, instances, Fast_Run) follows P3. Detailed in `data-generator-spec.md`; the DAG order and its probe citations live
in data-model §2.11 and are restated in the phasing skeleton (`_lead-decision-brief.md` D6).

**Capability flags.** A small runtime registry the BFF exposes to the SPA and gates internally:

| Flag | Source of truth | Effect when absent/false |
|---|---|---|
| `otaBridgeAvailable` | Bridge health-check reachable at startup + periodic ping | BPT component operations, similar-defects and the ADR 0003 Addendum 3 surfaces degrade to "unavailable" UI state, not silent no-ops (ADR 0003). Step-parameter definition is **not** gated on it — plain REST since probe 9 |
| ~~`bptLicensed`~~ | ⚠️ *Withdrawn 2026-11-26 (plan review):* the flag's premise — REST 403 on `/components` means "not licensed" — is wrong. The 403 is **structural** (components must sit under a subfolder's `ComponentFactory`), not a licence gate; BPT is writable over OTA on the same target (probe 8) | BPT availability follows `otaBridgeAvailable`; REST has no BPT surface either way |
| `saasOnlyOpsAvailable` | Whether the target's Swagger doc's `SAAS_ONLY`-flagged Site Admin ops (28 of 178 — api-ref §1) respond, probed once per target at connect time | On-prem targets hide audits/customers/orphan-users/some `roles` SA screens rather than surfacing a hard error per click |
| `versionControlSupported(entity)` | Static: requirements, tests, resources only (data-model §5) | Check-in/out UI hidden for every other entity type |

### 2.3 OTA bridge sidecar (optional)

Detailed in ADR 0003. ⚠️ *Corrected 2026-11-26 (plan review):* this used to say the sidecar owns
"exactly three" REST gaps. Test-parameter definition left the list — it is plain REST (probe 9) and is
now built (probe 41, P2 #45). The two remaining **REST-unreachable** gaps are BPT components and
similar-defects; on top of those, ADR 0003 **Addendum 3** names the further OTA-only surfaces from the
NO-verdict recheck (Business View graphs, report templates, KPI types, alerts, data-hiding per group),
all **read-only verified — writes `UNVERIFIED`** (Q39), plus a one-time per-project read of the RBT
Testing Policy matrix for Analyze. It is not a general escape hatch for convenience.

> **⚠️ UPDATE 2026-08-13 — sidecar has a verified reachable target [probe8].** Probe 7's "no reachable
> target" conclusion is superseded: using ALM's own deployed client
> (`%LOCALAPPDATA%\HP\ALM-Client\<version>\OTAClient.dll`) rather than a hand-extracted payload,
> `InitConnectionWithApiKeyEx` connects and authenticates cleanly through the SaaS SSO front door, and
> writes succeed — a test folder/test and a business component were each created and deleted via OTA
> [probe8]. The capability-flag design above (`otaBridgeAvailable`) still stands unchanged: mainline BFF
> and SPA remain fully functional with the bridge absent, and the flag now gates a genuinely buildable
> feature rather than a permanently-degraded one. The **implementation-language decision (.NET vs
> Python + pywin32) is live again** and should be scheduled per the phased plan. Environment
> constraints carried forward and reconfirmed necessary: a **32-bit Windows host process**, a
> **version-matched client copied from ALM's own deployed install** (not an installer-extracted
> payload — this substitution was the actual Probe 7 failure cause), **per-user COM registration
> written from a 32-bit process**, and **separate type-library registration**
> (`RegisterTypeLibForUser`) [probe8].

---

## 3. Data flow walkthroughs

### 3.1 Render a defect grid

1. SPA requests the defects grid view; BFF's metadata service returns (from cache, or refreshes)
   `customization/entities/defect/fields` — 42 fields on the probed sandbox, 8 type identifiers,
   `Required`/`Editable`/`Filterable`/`List-Id` per field (api-ref §6.8, live-probe Probe 2). The SPA's
   field-renderer registry uses this to build column definitions and the filter-builder's field list.
2. User applies filters + sort; the query translation layer emits Core grammar, e.g.
   `defects?query={severity[GT 2]; status[Open or Reopen]}&order-by={status;name[DESC]}`
   (AND-only between `severity` and `status`, api-ref §4.1, §4.3) plus `page-size`/`start-index`
   (api-ref §4.4, 1-based `start-index`, default page size 100, hard cap 2000 silent on Core).
3. BFF issues the GET through the pooled session (keepalive already current), parses
   `{"entities":[…], "TotalResults": n}` (api-ref §3.1), and returns Alt-ALM's own paged JSON shape to
   the SPA — it never forwards the raw ALM envelope, so the query-grammar limits above are Alt-ALM's
   problem to hide or surface deliberately, not the SPA's.
4. If `TotalResults` exceeds the returned page and the requested `page-size` was ≥2000, the BFF flags
   a truncation warning rather than silently under-reporting (§2.2 hazard table).

### 3.2 Create a requirement with rich text + embedded image

1. SPA submits a requirement create with a rich-text `description` containing an inline image the user
   pasted/uploaded.
2. BFF's write-safety client first uploads the image as an attachment via **hand-built multipart**
   (explicit boundary, CRLF discipline, text parts before the `file` part, `file` part last,
   `ref-subtype=1`) to `.../requirements/{id}/attachments` — this requires the requirement to already
   exist, so a bare requirement (`name`, `parent-id`, `type-id` — the deterministic field order from
   §2.2) is created first, HTTP 201 (api-ref §6.1), then the attachment POST follows, HTTP 201
   (api-ref §6.6, data-model §6, "confirmed working via hand-built multipart 3/3 sessions").
3. The BFF rewrites the rich-text HTML's `<img src>` to the attachment's **full absolute REST URL**
   (`https://…/qcbin/rest/domains/…/requirements/{id}/attachments/{name}`) or a `data:` URI — a bare
   filename or relative path has its `src` attribute silently stripped by the sanitizer (tag survives,
   attribute doesn't), so the BFF must never emit either form (api-ref §6.6, "Result on readback"
   table).
4. The BFF PUTs the finished `<html><body>…</body></html>` document to `description`/`req-rich-content`
   (api-ref §7). Any literal `<`/`>` sequences in user-typed free text that look like a tag (most
   sharply, parameter-style tokens) are HTML-entity-pre-encoded before send, or the sanitizer destroys
   them (api-ref §6.4). The response is treated as authoritative and re-rendered to the SPA — round-trip
   is **not** byte-identical (whitespace pretty-printing, implicit `<tbody>`, `<script>` stripped,
   api-ref §7), so the SPA's editor must diff against the canonicalized server copy, not the pre-submit
   local copy.

### 3.3 Execute a manual test (Fast_Run synthesis)

Direct `POST runs` is a **verified dead end** — 8 attempts across two probe rounds, both failure modes
reproducible (`"Fail to get a must number attribute 'TESTSET'"` on baseline shapes; `"Failed to post
step"` once denormalized name fields are added — data-model §2.9). The only confirmed creation path:

1. Preconditions already exist from the DAG (data-model §2.11): a `test-instance` under a `test-set`
   under a `test-set-folder`, with `cycle-id` = the **test-set** id (legacy-naming trap — `cycle-id`
   never means "release cycle" here, data-model §2.7) and `test-id` = the design test.
2. BFF issues `PUT test-instances/{id}` with a `status` value (e.g. `"Passed"`). The server
   synthesizes a full `run` entity server-side — `subtype-id="hp.qc.run.MANUAL"`, an
   **auto-generated, non-overridable name** `Fast_Run_<M>-<D>_<HH-MM-SS>` (data-model §2.9, §6).
3. Verified side effects the BFF relies on and surfaces to the UI, not re-derives itself: run-steps
   auto-copy from the test's design-steps (count matches exactly), and the test-instance's own status
   mirrors the run's status on readback (data-model §2.9, Probe 6).
4. Verified non-effects the BFF must not assume: **no eager run-step→run status aggregation** —
   flipping an individual run-step to `Failed` does not recompute the parent run's status (observed
   after a force-set `Passed`, not an exhaustive matrix — data-model §2.9). If Alt-ALM's UI wants a
   run's overall status to reflect its steps, the BFF (not the server) must compute and PUT that
   rollup explicitly.
5. Individual run-steps are then PUT-able (`runs/{id}/run-steps/{sid}`) as the user marks each step
   Pass/Fail during execution — this is the "manual runner" UI's actual write path; there is no
   separate "start run" server call beyond the initiating instance-status PUT.

---

## 4. Cross-cutting concerns

### 4.1 Error taxonomy

ALM's documented `Id` catalogue (api-ref §3.4) maps to Alt-ALM user-facing categories:

| `qccore.*` id | HTTP | Alt-ALM category | UI treatment |
|---|---|---|---|
| `general-error` | varies (400/500 seen) | Generic server error | Show server `Title` verbatim; log full body server-side |
| `required-field-missing` | 400 | Validation | Highlight field, show label from metadata |
| `invalid-list-field-value`, `invalid-value-type-for-field` | 400 | Validation | Highlight field; re-fetch metadata (list may have changed) |
| `invalid-filter-expression` | 400 | Query-builder bug | Surface to developer console, not raw to end user |
| `unknown-field-name` | 400 | Metadata drift | Trigger metadata cache invalidation + retry once |
| `entity-not-found` | 404 | Not found | Standard 404 UI state |
| `lock-failure`, `check-in-failure`, `check-out-failure`, `undo-check-out-failure` | 409/other | Concurrency/VC conflict | "Someone else is editing this" UI state |
| `operation-forbidden` | 403 | Permission | Standard 403 UI state; also the BPT-license-gate signal (§2.2 capability flags) |
| `session-has-expired` | 401 | Session | Silent re-login + retry once, transparent to user |
| ~~`bulk-operation-failed`~~ | ~~409~~ | — | ⚠️ *Removed 2026-11-26 (plan review):* documented, but unreachable on this server — there is no bulk write endpoint (probe 29). Alt-ALM's own multi-row operations report a per-row outcome list built from single-entity writes |

`400` and `403` are explicitly documented **catch-alls** covering multiple distinct causes each
(api-ref §3.4) — the BFF must never infer a specific cause from status code alone; it always parses
`Id`/`Title`. Errors are **per request, never per field or per row** (probe 29): a refused field is named
by its **display label** in prose with `problems: []` (probe 32), so mapping it back to an input is a
labelled heuristic. Any HTTP status **not** in this table (**5xx-verify**: every 5xx on a write is
"unknown outcome," per the write-safety client's §2.2 hazard entry) triggers the verify-by-query flow
before any user-facing error is shown, so the user is never told "failed" when the row may in fact
exist. The one exception is a 5xx title listed in `AlmKnownRefusals` (probe-gated; one entry,
probe 41), which is reported as a refusal. An unresolved `UNKNOWN` is served as HTTP 502 and the UI
never offers Retry on it.

### 4.2 Logging and masking

`Secrets/` content (API key, client secret, and any values read from `ALM_API_credentials.json`) is
never logged, printed, or forwarded — per `CLAUDE.md`'s hard constraint, restated here because the BFF
is the one process with access to it. Concretely: the session manager references the secrets file by
path at startup, holds the parsed key in memory only, and the write-safety client's request/response
logging redacts the `Authorization`/cookie headers and any field whose name matches a
configurable secrets-pattern list before it reaches disk or an observability sink. Probe-log discipline
mirrors this: host/domain/project/key strings are masked the same way in any diagnostic capture, per
the convention already established in `live-probe-log.md`.

### 4.3 Configuration

Per-target config (domain, project, base URL, enrolment, generator allowlist membership — there is
**no** `sandbox:` flag, see §1) lives outside `Secrets/` in ordinary application config; only the API key/secret pair is
secret-classified. Capability flags (§2.2) are probed at connect time and cached per target, not
globally, since SaaS-only op availability and BPT licensing are properties of the target, not of
Alt-ALM itself.

### 4.4 Deployment shape

Single Spring Boot JAR serves the API and the built SPA static bundle — one deployable artifact, one
process, matching D2's stack decision and keeping the "BFF is the only thing that talks to `/qcbin`"
invariant simple to operate. The OTA bridge (ADR 0003), when present, is a **separate optional Windows
service** — COM/OTA is Windows-only, so it cannot be folded into the mainline JAR without forcing the
whole BFF onto Windows; isolating it keeps the mainline deployable on any OS the JVM runs on and makes
"bridge absent" a normal, first-class runtime state (capability flags, §2.2) rather than a startup
failure.

**Chosen target (2026-11-26, user):** one Windows server on the office LAN, the JAR run as a Windows
service, bound to the LAN interface (not `127.0.0.1`), one shared API key, no app-level login — see
§1 Deployment for the accepted consequences and deployment-track item D1 (Origin/`Sec-Fetch-Site`
check on writes). Because the host is Windows, the OTA bridge *can* share it if it is ever built; the
reasons for keeping it a separate process (32-bit host, COM registration, optional at runtime) still
apply.

---

## 5. Honest gaps — what Alt-ALM will NOT do

| Capability | Reason |
|---|---|
| Raw-SQL / Excel-style Project Reports authoring, `run-query` | `run-query`/`run-query/export` is literal SQL execution — out of scope by `CLAUDE.md`'s documented-REST-only hard constraint; a risk-register entry, never an implementation path (api-ref §6.9) |
| Timeslots, host/lab scheduling beyond `bv-hosts`/`host-groups` CRUD | Timeslot resources confirmed absent from the 1,111-op resource-list inventory; no REST surface found (api-ref §9) |
| Libraries and baselines (create/compare/pin) | No REST surface found across two research waves and the write-probe rounds; UI-inventory marks every library/baseline operation NOT-VIA-API (alm-ui-feature-inventory.md; api-ref §9) |
| Alert rules and follow-up flags | Confirmed absent from the resource-list inventory; zero REST hits (api-ref §9) |
| Full BPT (Business Process Testing) authoring via REST | `GET /components` → 403 or 404 depending on target; `GET /business-components` → 404. Effectively out of REST reach — the REST API itself has no BPT surface, regardless of OTA. **As of 2026-08-13, BPT authoring is confirmed reachable and writable via the OTA bridge** (`ComponentFactory` → subfolder → `ComponentFactory.AddItem`; a component was created and deleted — `live-probe-log.md` Probe 8), reversing the earlier "REST 403 = licence gate" read: the 403 was structural (owner/subfolder requirements), not permission-related. Scoped as an OTA-bridge feature per ADR 0003, not a general BPT client (data-model §2.9, `_lead-decision-brief.md` D3) |
| Dashboard/graph **authoring** (Alt-ALM will read existing dashboards) | Report/graph design is desktop-UI/client-side only; no REST creation surface. Alt-ALM's fallback is rendering its own charts client-side from raw entity queries, which is a different feature, not dashboard-authoring parity (alm-ui-feature-inventory.md) |
| ~~Test-parameter *definition* via REST~~ ⚠️ **No longer a gap** (corrected 2026-11-26, plan review) | Retracted by probe 9: test parameters are fully REST-writable (`test-parameters` with `parent-id`, `name`, `ref-count`), and Alt-ALM now lists, adds and removes them (probe 41, P2 #45). The original text follows for the record: Every REST shape fails with `"Test parameter does not exist"` — the underlying "Test parameter" object has no REST creation path (api-ref §9, data-model §6). **As of 2026-08-13, the OTA bridge closes the registration half of this gap**: a design step containing a `<<<token>>>` registers the parameter over OTA (`Count` 0→1 verified, `live-probe-log.md` Probe 8) — declaring one directly (`Test.Params.AddParam`) is a no-op. Setting the registered parameter's *default value* still fails (`"Invalid field type definition."`) and remains `UNVERIFIED`. With the OTA bridge absent, the generator still skips parameter definition per its capability flag (D6) |
| All 29 `OTA`-verdict features in the feasibility matrix (23 from the first OTA spike + 6 from the 2026-08-13 NO-verdict recheck, ADR 0003 Addendum 3; corrected 2026-11-26) (Baselines, Libraries, Alerts, Timeslots, Follow-up flags, Purge-runs, etc. — see `feasibility-matrix.md`) | **As of 2026-08-13, these are confirmed implementable via the OTA sidecar** — Probe 8 (`live-probe-log.md`) shows OTA connects, authenticates, and writes against this SaaS deployment using ALM's own deployed client; every candidate factory checked (Baseline, Library, Host, HostGroup, Milestone, KPI, ScopeItem, plus PurgeRuns/PurgeRuns2/SynchronizeFollowUps/AlertManager/ExtendedStorage on the connection) was reachable. They remain gated on building the Windows-only 32-bit OTA sidecar (ADR 0003), not on target reachability; REST itself still cannot reach any of them |
| PPT scope items, KPIs, Scorecard | No REST surface found; UI-inventory marks these NOT-VIA-API (alm-ui-feature-inventory.md) |
| Send-by-email (matching ALM's own templated send) | `POST .../{entity}/{id}/mail` body shape is undocumented and failed every probed shape (3 JSON + 1 XML, api-ref §9); Alt-ALM sends its own mail instead of replicating ALM's send-by-email feature |
| Arbitrary VBScript workflow-script behaviour | REST writes bypass workflow scripts by default (`CLIENT_TYPES_BYPASS_REST_WF`, api-ref §6.8); Alt-ALM's validation layer (§2.2) re-derives metadata-declared constraints only, not custom script logic, which is fundamentally unreachable over REST |

---

## Open items carried forward (not resolved by this document)

- Core query grammar's null-test and delimiter-escaping gaps remain `UNVERIFIED` (api-ref §4.1) — the
  query translation layer's conservative stance (§2.2) is a design mitigation, not a confirmed-safe
  workaround; a live probe should settle both before the query builder ships filter types that depend
  on them.
- `alm-web` dialect: settled by probe 15 (Q2/R11 closed) — group-by runs server-side on plain JSON;
  the dialect's flat envelope-free reads are undocumented, so a risk-register entry, not an
  implementation.
- Whether `IMAGE_COMPRESSION_LEVEL` (25.1+) re-encodes uploaded image bytes server-side is
  `UNVERIFIED` (api-ref §6.6) — relevant to the generator's byte-comparable image round-trip tests.
- ~~Release-folder root id is `UNVERIFIED`~~ — closed by probe 15 (id 1 "Releases" on the sandbox);
  still discovered at runtime, never pinned.
- Alt-ALM's own authentication is **not** carried forward for the office-LAN deployment (user,
  2026-11-26, §1 Deployment); it becomes a prerequisite again only if Alt-ALM leaves the LAN or
  targets an ALM instance that is not dev/qa/test.
