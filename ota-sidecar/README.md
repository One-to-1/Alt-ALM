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
| `POST /rbt-policy?domain=D&project=P` | reads the four RBQM tables over OTA (read-only in ALM), writes `D__P.json` into `--policy-dir` (the BFF's `alt-alm.rbt.policy-dir`), returns it |

Refused with 403: a `Host` other than `localhost`/`127.0.0.1` (DNS rebinding), any request carrying `Origin`
(a browser). It refuses to start as a 64-bit process. Errors come back as 502 `ota-failed` with the COM message
**masked** (URL, host, key, secret, domain, project) - the version-mismatch message names the ALM host.

Prerequisites on the machine: an OTA client **matching the server version**, registered per-user from a 32-bit
process (`scripts/probe/ota-register-user.ps1`). ⚠️ As of 2026-12-03 the registered client is 19.00 and the sandbox
server is 20.00, so the export answers 502 with that mismatch; `TDConnect/TDConnect_26.1CE_SAAS.exe` is the
candidate client and is not installed (needs the user's OK).

The output format is `alt-alm.rbt-policy/1`, identical to `scripts/probe/rbt-policy-export.ps1`, which this replaces.
