# Deploying Alt-ALM to the office server

Decided 2026-11-26: one Windows server on the office LAN, one shared ALM API key, no Alt-ALM login (ADR 0004
Addendum 2). Set up 2026-12-02 on the server that already hosts the ADO UI, mirroring how that is run.

| | |
|---|---|
| URL | `http://<server-ip>:8080/` (LAN; the hostname did not resolve from a client in testing) |
| Layout | `C:\AltALM\` - `jre\` (Temurin 25 JRE, unzipped, no installer), `app\bff.jar`, `spa\` (built SPA, served by the BFF as static files), `Secrets\`, `rbt-policy\`, `generator-runs\`, `logs\altalm.log` (Spring's rolling log), `run.ps1`, `ota-sidecar\`, `run-ota.ps1` |
| Start | Scheduled task `AltALM`: at boot, as SYSTEM, `run.ps1` restarts the JVM if it ever exits |
| OTA sidecar | `C:\AltALM\ota-sidecar\altalm-ota-sidecar.exe` (.NET Framework 4.8, 32-bit), task `AltALM-OTA`: at boot, as SYSTEM, `run-ota.ps1` restarts it; listens on **loopback** 8091 only. Uses the machine-wide OTA client (`TDAPIClient` 20.00.0.174). Logs to `logs\ota-sidecar.log` |
| Network | Firewall rule `AltALM (company LAN)`: TCP 8080 from `192.168.0.0/16` only - the same scope as the ADO UI's rule |
| Secrets | `C:\AltALM\Secrets\` holds `ALM_API_credentials.json` and `local.properties`; ACL is SYSTEM + Administrators only, nothing inherited. Copied once, with the user's approval; the redeploy script never touches them |

`run.ps1` (in `scripts/deploy/`) points every path at `C:\AltALM` on the command line, so `local.properties`
is used unchanged. The SPA is served from `spring.web.resources.static-locations=file:C:/AltALM/spa/` - same origin
as the API, so no CORS and the Origin/Host guard (D1) applies as designed.

**Redeploy** from a dev machine with the SSH alias set up: `scripts/deploy/redeploy.sh` - builds both halves,
stops both tasks and everything running from `C:\AltALM`, copies the jar, SPA, sidecar and both run scripts, registers
`AltALM-OTA` on its first run, starts both and waits for health (`sidecar UP, 32-bit, OTA registered: True`, then
`healthy`). The dev machine's `.claude/settings.local.json` allows Claude Code to run it.

⚠️ Writes from the office go to every enrolled project under the one API user (R22). Two enrolled projects are
version-controlled, and a REST edit of a checked-in record there is untested (SESSION-STATE).

## Operator runbook (D4)

Everything below happens on the server, as an administrator, in `C:\AltALM\Secrets\local.properties` unless it says
otherwise. After any edit there, restart the app: `Stop-ScheduledTask AltALM`, stop the `java.exe` running from
`C:\AltALM\jre` (the task stops its PowerShell, not the JVM), `Start-ScheduledTask AltALM` - or just run the redeploy.

⚠️ **Everyone on the office LAN can read and write every enrolled project, as the one API user** (R22). ALM attributes
every change to that user. Enrolment is the only control.

**Enrol a project** - append it to the one comma-separated line, as `DOMAIN/PROJECT` (the sandbox in
`ALM_API_credentials.json` is always readable and need not be listed):

```
alt-alm.alm.readable-projects=DOM1/PROJ1,DOM2/PROJ2,DOMAIN/PROJECT
```

It appears in the project picker after the restart and is writable at once. The record generator follows the same list
(enrolment is its only allowlist since 2026-12-03; `execute-enabled=true`), so it can generate into it too. An old
`alt-alm.generator.allowed-projects` line is ignored and can be deleted. Risk
analysis needs that project's policy file once: open an analysis-type requirement, Risk Analysis tab, **Read policy from
ALM** (uses the OTA sidecar). Nothing else needs setting up per project.

**Remove a project** - delete it from that line, then restart. Its
policy file in `rbt-policy\` and any generator manifests in `generator-runs\` can stay; nothing reads them for an
unenrolled project.

**Rotate the API key** - from the app: My Homepage -> Connection health -> **Change the ALM API key…** (P7c,
2026-12-09). Anyone on the LAN may change it; nobody can read it back. The server logs in with the new key first (a key
ALM refuses changes nothing), then rewrites `C:\AltALM\Secrets\ALM_API_credentials.json` atomically (only `api_key` /
`api_secret`), swaps the key in memory and retires open sessions. The OTA sidecar re-reads the file on every request,
so **no restart** is needed. Editing the file by hand still works, but then restart **both** tasks (the BFF holds the
key in memory). Never copy the file anywhere else; the redeploy script deliberately does not touch it.

**Let users reach the server by a new name** (a DNS alias, a new IP) - every other name gets 403 `unknown-host` on every
page (the DNS-rebinding defence). List every name users type, with the port if they type one:

```
alt-alm.security.allowed-hosts=altalm.office.local,altalm.office.local:8080,192.168.2.181:8080
```

Setting it replaces the default (this machine's own names), so include those you still need. `*` turns the check off -
don't.

**The OTA sidecar** (Risk "Read policy from ALM", Similar Defects) - if those features answer "no OTA sidecar" or
"not answering": `Get-ScheduledTask AltALM-OTA`, `Invoke-RestMethod http://localhost:8091/health`, and
`logs\ota-sidecar.log`. A message about the OTA version not matching the server means ALM was upgraded: install the
matching TDConnect client on the server (it updates the machine-wide `TDAPIClient`), then restart `AltALM-OTA`.
