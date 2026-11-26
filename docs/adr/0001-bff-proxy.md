# ADR 0001 — Backend-for-frontend proxy, not direct browser access

- Status: Accepted
- Date: 2026-08-12

## Context

Alt-ALM is a new web front end for OpenText ALM/Quality Center's `/qcbin` REST API. The first
architectural fork is whether the SPA calls `/qcbin` directly from the browser, or whether a
server-side component sits between them.

ALM's session model, verified against our ALM 26.1 sandbox (`docs/research/alm-api-reference.md`
§2, hereafter api-ref):

- `POST /qcbin/rest/oauth2/login` with `{"clientId","secret"}` sets a **full cookie set in one call**
  — `LWSSO_COOKIE_KEY`, `QCSession`, `XSRF-TOKEN`, `ALM_USER`, `JSESSIONID` (api-ref §2.1). This is a
  server-held session, not a bearer token a browser could attach to cross-origin requests cleanly.
- Every non-GET call requires an `X-XSRF-TOKEN` header echoing the `XSRF-TOKEN` cookie value; a POST
  without it returns **401** with a documented `qccore.general-error` body, reproduced identically
  across every probe run (api-ref §2.2). This is a same-origin-style double-submit pattern that a
  cross-origin SPA cannot satisfy without either exposing the ALM host's cookies to browser JS
  (defeating `HttpOnly` protections the vendor may rely on) or re-implementing a cookie-jar proxy
  anyway.
- No CORS allowance for arbitrary third-party origins is documented or observed; ALM's web client is
  served from the same origin as `/qcbin` by design.
- API keys inherit the underlying user's full permission scope (api-ref §2.4) — embedding one in
  browser-reachable code would leak a credential with real write access to the target ALM project.

`CLAUDE.md` and `_lead-decision-brief.md` D1 both anticipate this: "A browser almost certainly cannot
call `/qcbin` directly" is stated as a known design problem to solve, not assume away, and D1 records
the BFF as the answer, with the specific probe-derived hazards it must own.

## Decision

Alt-ALM is a **backend-for-frontend (BFF) architecture**: SPA → Alt-ALM BFF (its own clean JSON API,
app-level auth) → ALM Core/Deprecated/v2/SA REST. The BFF is the **only** component that ever holds
ALM session cookies, the service-account API key, or constructs `/qcbin` requests. It is also the
single enforcement point for every probe-derived client hazard, restated from `architecture.md` §2.2:

- Deterministic `Fields`-array serialization order on every write (api-ref §3.2 — wrong order produces
  opaque NPE-style 500s on otherwise-identical data).
- 5xx-on-write = "unknown outcome, verify by query" — never "failed" (api-ref §3.3, a 500 was observed
  to have silently committed a row).
- XSRF header injection, session keepalive (`GET`/`PUT site-session` before the 60-minute idle
  timeout, api-ref §2.2), and `Accept`-header discipline (missing/wrong `Accept` returns a branded HTML
  error page instead of parseable JSON, api-ref §3.4).
- Bulk-write 409 partial-failure parsing, per-item (api-ref §4.5).
- Runtime root/List-Id discovery — never hardcoded (api-ref §6.1, §6.8).

None of this is enforceable client-side in a browser without duplicating the BFF's logic in every
consumer and still failing on the credential-exposure and same-origin/XSRF problems above.

## Consequences

- One extra network hop and one extra deployable component versus a "thin static SPA talking straight
  to ALM" design — accepted as the cost of the credential and session-cookie problem being otherwise
  unsolvable for a third-party browser client.
- The BFF becomes the sole owner of ALM sessions; its availability is now a dependency for every
  Alt-ALM feature, including read-only ones. This is judged acceptable because ALM itself requires a
  live session for reads too — there is no meaningfully more "direct" path being given up.
- Alt-ALM gets to define its own clean API contract for the SPA, decoupled from ALM's `Fields`/`values`
  envelope quirks (api-ref §3.1) and dual query-grammar generations (api-ref §4) — the SPA never has to
  learn ALM's wire format at all.
- The BFF is a single point of enforcement for the write-safety hazards above, which is the whole
  point of D7 (`0007` is folded into `architecture.md` §2.2 rather than getting its own ADR, since it
  is a direct consequence of this decision, not an independent fork).

## Alternatives considered

- **Direct browser → `/qcbin`.** Rejected: no CORS story, cookie-based session with `HttpOnly`-style
  protections a browser client cannot faithfully reproduce, and API-key credential exposure in
  client-shipped code. Would also push every write hazard in `architecture.md` §2.2 into the SPA,
  duplicated per client.
- **A thin reverse proxy (no business logic) instead of a full BFF.** Rejected: a reverse proxy that
  merely forwards cookies/headers still cannot own the deterministic-field-order and 5xx-verify
  requirements, which need request/response inspection and retry logic, not just header pass-through.
  It would also still expose the raw ALM `Fields`/`values` envelope to the SPA, undermining the "clean
  API" benefit above.
- **A serverless/edge-function layer instead of a long-lived server process.** Rejected at this stage:
  session pooling and keepalive scheduling (ADR 0002, ADR 0004) are naturally long-lived-process
  concerns; a stateless-per-invocation model would need external session storage for no offsetting
  benefit given the BFF's other duties (metadata caching, generator engine).

## Addendum 1 — the CORS premise is now probe-verified (2026-08-13)

This ADR's context said "no CORS allowance for arbitrary third-party origins is **documented or
observed**". That was an absence of evidence. Probe 14 tested it directly, prompted by a hosting
question (could the SPA live on GitHub Pages and skip the server entirely?):

- `OPTIONS` preflight for a cross-origin login POST → **501 Not Implemented**, no CORS headers.
- `GET is-authenticated` with an `Origin` header → 302 to the login form, no CORS headers.
- `POST oauth2/login` with an `Origin` header → **200, and still no `Access-Control-Allow-Origin`**.

**The decision stands, now on evidence rather than expectation.** The third result is the trap worth
recording: the server processes a cross-origin request perfectly well, so anyone testing with curl or
Postman sees 200 and concludes direct browser access works. Only a real browser enforces CORS, and
only the *missing response header* reveals the problem. A static-SPA-only deployment is closed off by
mechanism, not by preference.

**Deployment consequence.** Because there must be a server process, the cheapest correct shape is a
**single deployable on a single origin** — Spring Boot serving the built SPA as static resources.
That needs no CORS configuration at all, whereas splitting the SPA onto static hosting with the BFF
elsewhere would require owning a CORS config *and* cross-site cookie handling (`SameSite=None`, plus
Safari tracking-prevention behaviour) for no benefit. Running both on `localhost` is the same shape
and costs nothing, which is the current plan (see `risks-and-open-questions.md` Q42).

## Addendum 2 — what the BFF enforces, and where it runs (2026-11-26)

Recorded after a plan review against the code and probe log (`docs/plan/plan-review-2026-11-26.md`).
The Decision above stands; three of its premises changed.

- ⚠️ **There is no bulk write to parse.** The "bulk-write 409 partial-failure parsing" bullet described
  an endpoint this server does not have (probe 29): a multi-entity JSON body is parsed as one entity
  and 500s, and the XML `<Entities>` wrapper is refused 400. Writes are **single-entity**; anything
  "bulk" in Alt-ALM — the generator, a future bulk update (#106) — is a per-row loop in the BFF with
  per-row verification. The bullet is superseded, not merely unimplemented.
- **5xx-on-write = unknown has one evidence-gated exception.** `AlmKnownRefusals` lists error titles a
  probe has shown commit nothing, and maps them to `REJECTED`. One entry so far (`Duplicate Test
  Parameter:`, probe 41). Each entry is a claim about the server that needs its own probe — the
  default remains "verify by query".
- **Deployment (user decision, 2026-11-26).** Alt-ALM runs on **one Windows server on the office LAN**
  for the whole office, using **one shared API key**, against a **dev/qa/test** ALM instance. The
  "app-level auth" in the Decision's first line is **not** part of that deployment — see ADR 0004
  Addendum 2. The BFF therefore listens on the LAN, and any office machine can read and write every
  enrolled project. What the BFF still owes, because the LAN decision does not cover it: an
  **Origin / `Sec-Fetch-Site` check on writes**. `POST …/attachments` takes `multipart/form-data`, a
  CORS "simple" request, so without it a page on *any outside website*, open in an office browser,
  could make that browser upload into an enrolled project. That is scheduled as the deployment track's
  first item in `implementation-plan.md`.
