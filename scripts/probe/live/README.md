# Live checks through the running BFF (sandbox only)

Moved here from session scratchpads on 2026-12-01 so they survive. Each one reads credentials from
`Secrets/ALM_API_credentials.json` at runtime, talks to the sandbox only, and prints only pseudonyms,
counts, ids and status codes. Start the BFF first (see `docs/research/SESSION-STATE.md`), and run one
Maven process at a time.

| Script | What it does | Run |
|---|---|---|
| `alm_snapshot.py` | ALM-direct baseline of the sandbox, then a delta against it | `python scripts/probe/live/alm_snapshot.py . save base.json` / `... . diff base.json` |
| `gen_live_s5.py` | Generator S5: preview → run → status → cleanup over `/api/generator` | `python scripts/probe/live/gen_live_s5.py scripts/probe` |
| `gen_live_s6.py` | Generator S6 plan (trees, traces, release branch) end to end | `python scripts/probe/live/gen_live_s6.py . [seed]` |
| `gen_live_s7.py` | Generator S7 plan (test chain, defects, defect links) end to end | `python scripts/probe/live/gen_live_s7.py . [seed]` |
| `gen_cleanup.py` | Cleans up one generator run by id (preview, then execute) | `python scripts/probe/live/gen_cleanup.py . <runId>` |
| `param_edit_live.py` | P2 test-parameter edit route: rename, clear, duplicate, stale, wrong owner | `python scripts/probe/live/param_edit_live.py` |
| `rbt_analysis_live.py` | #18 risk analysis through the BFF: builds a small analysis tree, previews, applies, reads results back (BFF needs `--alt-alm.rbt.policy-dir`) | `python scripts/probe/live/rbt_analysis_live.py` |

Set `PYTHONIOENCODING=utf-8` on Windows. They write to the sandbox (records are kept, per the probe
policy in CLAUDE.md); never point them anywhere else.
