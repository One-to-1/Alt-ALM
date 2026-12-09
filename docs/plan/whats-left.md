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
Tests: 1565 BFF + 422 SPA green.

## 1. Next up — no decision needed

| # | Item | Notes |
|---|---|---|
| 1 | **Polish pass** | A Firefox walk through every module, fixing what it finds in one batch. Includes a visual check of the new Libraries panel (its API and bundle are verified on the office server). |
| 2 | **Gap list** | Move a record to another folder (the `parent-id` write is UNVERIFIED and needs a sandbox probe first); create several new cycles at once; runner keyboard shortcuts; the "Unattached" test-set folder. |

## 2. Waiting on a decision from the user

| # | Item | The question |
|---|---|---|
| 3 | **P7c: rotate the ALM API key from the portal** | There is no Alt-ALM login, so anyone on the LAN could call this route. How should it be guarded? Options: an admin passphrase whose hash is set at deploy time, localhost only, or the caller must also present the current secret. |
| 4 | **`.impeccable/`** (untracked) | Commit it as the design context, or add it to `.gitignore`? |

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

- `-Pcontract` (the live contract suite) has not been re-run since 2026-08-21. Run it with the local BFF stopped.
- Whether `BaselineRootFactory` lists anything is UNVERIFIED (it listed no roots); the Libraries panel does not use it.
- The Libraries panel is slow on the office server (17-92 s per project, mostly OTA's connect); a per-project
  connection cache in the sidecar would fix it if it matters.
- Libraries v2 (if wanted): compare two baselines, and links from a part to its folder in Test Plan / Requirements.
