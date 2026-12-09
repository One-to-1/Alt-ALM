# What is left — 2026-12-09

One list of everything not yet done, in working order. The phase-by-phase status lives in the
"Status and replan" table at the top of [implementation-plan.md](implementation-plan.md), and the
detail for each item is in [SESSION-STATE.md](../research/SESSION-STATE.md). Remove an item from this
file in the same PR that finishes it.

## Done so far (headline)

P0, P1, P2, P3, P4a, P4b and P5 are complete, and so is the deployment track (office server at
`192.168.2.181:8080`). P7a (the glass design) and P7b (all six My Homepage cards) are complete. The
UI critique fixes (#74–#84, including browser Back and resizable columns) are merged.
Tests: 1561 BFF + 417 SPA green.

## 1. Next up — no decision needed

| # | Item | Notes |
|---|---|---|
| 1 | **P7d step 2: read-only Libraries panel** | Sidecar `GET /libraries` → BFF proxy → SPA panel; rail entry Libraries goes from NEEDS_SIDECAR to a panel. Plan and OTA facts in SESSION-STATE (probe 71). Built against sandbox library 1002. |
| 2 | **Polish pass** | A Firefox walk through every module after P7d, fixing what it finds in one batch. |
| 3 | **Re-run the probe-68 library census** | The last run got "Failed to Connect Project" on the other projects (possibly OTA sessions leaked by crashed runs). Read-only. Until it runs, "no project has libraries" stays UNVERIFIED. |
| 4 | **Gap list** | Move a record to another folder (the `parent-id` write is UNVERIFIED and needs a sandbox probe first); create several new cycles at once; runner keyboard shortcuts; the "Unattached" test-set folder. |

## 2. Waiting on a decision from the user

| # | Item | The question |
|---|---|---|
| 5 | **P7c: rotate the ALM API key from the portal** | There is no Alt-ALM login, so anyone on the LAN could call this route. How should it be guarded? Options: an admin passphrase whose hash is set at deploy time, localhost only, or the caller must also present the current secret. |
| 6 | **`.impeccable/`** (untracked) | Commit it as the design context, or add it to `.gitignore`? |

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
- Library parts: the per-library part list needs a `LIBPRT_LIB_ID` filter. Whether `BaselineRootFactory` can be
  filtered is UNVERIFIED (it listed no roots).
- The office server is deployed through #85. Later PRs are docs and probes only, so redeploy with P7d.
