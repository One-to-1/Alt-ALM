# What is left — 2026-12-09

One list of everything not yet done, in working order. The phase-by-phase status lives in the
"Status and replan" table at the top of [implementation-plan.md](implementation-plan.md), and the
detail for each item is in [SESSION-STATE.md](../research/SESSION-STATE.md). Remove an item from this
file in the same PR that finishes it.

## Done so far (headline)

P0, P1, P2, P3, P4a, P4b and P5 are complete, and so is the deployment track (office server at
`192.168.2.181:8080`). P7a (the glass design) and P7b (all six My Homepage cards) are complete. The
UI critique fixes (#74–#84, including browser Back and resizable columns) are merged, and P7d's read-only
Libraries panel is built (2026-12-09).
Tests: 1522 BFF (`-Pcontract` adds 49 live tests, green against the sandbox 2026-12-09) + 449 SPA green. P7c (rotate
the ALM key from the portal) is built. The gap list from the
stock web-client survey is done: Move to… (probe 72), Unattached (probe 73), runner keys (incl. ALM's Ctrl+Alt+P/F),
Multiple New Cycles.

## 1. Next up — no decision needed

Nothing. The polish pass is done (2026-12-09): every module walked in Firefox, light and dark, and what it found fixed
in one batch (see SESSION-STATE). One question it raised, for the user rather than a fix: Test Lab's tree lists test
sets under their folders, but Test Plan's tree does not list tests under theirs (ALM's does) - say if wanted.

## 2. Waiting on a decision from the user

Nothing (2026-12-09): P7c was decided and built (anyone may change the key, nobody can read it); `.impeccable/` is
committed (its per-session `hook.cache.json` is git-ignored).

## 3. P6 features not built

These are OTA-reachable at most, and several have been verified as readable over OTA only (Q39). User, 2026-12-09:
**wanted, but not now** - report templates, scorecard / KPIs, alerts and follow-up flags (the rest: only if asked):

- alerts and follow-up flags;
- scorecard / KPI;
- report templates;
- data-hiding;
- timeslots;
- pinned test sets;
- mail.

## 4. Housekeeping

- Whether `BaselineRootFactory` lists anything is UNVERIFIED (it listed no roots); the Libraries panel does not use it.
- OTA panels on the office server: a project's FIRST call after a restart took 17-92 s (census, 2026-12-09); repeat
  calls take 4-9 s (Libraries 6-9 s, Business Models 4 s). A sidecar connection cache is not needed unless that
  first call becomes a complaint.
- Libraries v2 (if wanted): compare two baselines, and links from a part to its folder in Test Plan / Requirements.
