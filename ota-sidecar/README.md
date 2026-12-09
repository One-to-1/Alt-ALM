# OTA sidecar

ADR 0003's optional Windows sidecar: the only Alt-ALM process that loads COM. .NET Framework 4.8, **x86**, because
the OTA client is a 32-bit in-process COM server. It listens on **loopback only**, for the BFF on the same machine.

```
dotnet build ota-sidecar -c Release
ota-sidecar/bin/Release/net48/altalm-ota-sidecar.exe --credentials <ALM_API_credentials.json> --policy-dir <dir> [--port 8091]
```

| Route | What it does |
|---|---|
| `GET /health` | `{status, bits, otaRegistered}` - registered is not connectable; only an export proves the client/server pair |
| `GET /similar-defects?domain=D&project=P&ratio=R&(id=N\|text=T)` | ALM's Find Similar Defects (probe 59), read-only: `{ratio, ids}` in ALM's order, no score; with `id` the defect itself is left out |
| `GET /age-graph?domain=D&project=P[&groupBy=COL][&field=COL&cond=C]...` | ALM's defect Age graph (probe 66), read-only: `BugFactory.BuildAgeGraph` with a `TDFilter` built from the conditions (physical columns, ALM filter grammar) - `{columns, rows:[{name, cells}], total}` |
| `GET /time-graph?domain=D&project=P&type=progress\|trend&module=defect\|requirement\|test\|test-instance&since=yyyy-MM-dd[&groupBy=COL][&field=COL&cond=C]...` | ALM's Progress / Trend graph (probe 66), read-only: `GraphBuilder` with the module factory's `TDFilter` - `{startDate, columns, rows:[{name, cells}], total}`, rows one per day from `startDate`; "Empty graph data." is returned as no rows |
| `GET /bpm-models?domain=D&project=P` | ALM's Business Models (probe 67), read-only: `{models:[{BPMM_ID, BPMM_NAME, BPMM_PARENT_ID, BPMM_NOTATION, ...}]}` |
| `GET /bpm-model?domain=D&project=P&id=N` | one model with its elements (geometry, type, connector ends) and paths, read-only |
| `GET /libraries?domain=D&project=P` | ALM's Libraries (probe 71), read-only: `{folders:[{LIBFOL_ID, LIBFOL_NAME, LIBFOL_PARENT_ID}], libraries:[{LIB_ID, LIB_NAME, LIB_PARENT_ID, ..., parts:[{LIBPRT_ROOT_ENTITY, LIBPRT_ROOT_KEY, ...}], baselines:[{BL_ID, BL_NAME, BL_CAPTURE_STATE, ...}]}]}` - parts and baselines filtered by their owning library id and re-checked per row (an unfiltered part list returned another library's part) |
| `POST /rbt-policy?domain=D&project=P` | reads the four RBQM tables over OTA (read-only in ALM), writes `D__P.json` into `--policy-dir` (the BFF's `alt-alm.rbt.policy-dir`), returns it |

The credentials file is re-read on every request (P7c): when the BFF rotates the API key from the portal it rewrites
the file atomically, and the sidecar follows without a restart; a failed read keeps the last good copy.

Refused with 403: a `Host` other than `localhost`/`127.0.0.1` (DNS rebinding), any request carrying `Origin`
(a browser). It refuses to start as a 64-bit process. Errors come back as 502 `ota-failed` with the COM message
**masked** (URL, host, key, secret, domain, project) - the version-mismatch message names the ALM host.

Prerequisites on the machine: an OTA client **matching the server version**, registered per-user from a 32-bit
process (`scripts/probe/ota-register-user.ps1`). `TDConnect/TDConnect_26.1CE_SAAS.exe` (file version
20.0.0.174) matches the sandbox; installing it updated `OTAClient.dll` in place, in the existing `ALM-Client` folder.

The BFF calls it when `alt-alm.ota.sidecar-url` is set (e.g. `http://127.0.0.1:8091`); its `--policy-dir` must be the
BFF's `alt-alm.rbt.policy-dir`. The Risk panel's "Read policy from ALM" button goes through `POST /api/rbt/policy/refresh`.

The output format is `alt-alm.rbt-policy/1`, identical to `scripts/probe/rbt-policy-export.ps1`, which this replaces.
