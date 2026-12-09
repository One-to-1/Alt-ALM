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
Tests: 1516 BFF (1565 with `-Pcontract`, green against the sandbox 2026-12-09) + 443 SPA green. The gap list from the
stock web-client survey is done: Move to… (probe 72), Unattached (probe 73), runner keys (incl. ALM's Ctrl+Alt+P/F),
Multiple New Cycles.

## 1. Next up — no decision needed

| # | Item | Notes |
|---|---|---|
| 1 | **Polish pass** | A Firefox walk through every module, fixing what it finds in one batch. Includes a visual check of the new Libraries panel (its API and bundle are verified on the office server). |

## 2. Waiting on a decision from the user

| # | Item | The question |
|---|---|---|
| 2 | **P7c: rotate the ALM API key from the portal** | There is no Alt-ALM login, so anyone on the LAN could call this route. How should it be guarded? Options: an admin passphrase whose hash is set at deploy time, localhost only, or the caller must also present the current secret. |
| 3 | **`.impeccable/`** (untracked) | Commit it as the design context, or add it to `.gitignore`? |

## 3. P6 features not built

These are OTA-reachable at most, and several have been verified as readable over OTA only (Q39).
Build them only if they are wanted:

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
