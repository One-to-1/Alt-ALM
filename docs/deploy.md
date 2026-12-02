# Deploying Alt-ALM to the office server

Decided 2026-11-26: one Windows server on the office LAN, one shared ALM API key, no Alt-ALM login (ADR 0004
Addendum 2). Set up 2026-12-02 on the server that already hosts the ADO UI, mirroring how that is run.

| | |
|---|---|
| URL | `http://<server-ip>:8080/` (LAN; the hostname did not resolve from a client in testing) |
| Layout | `C:\AltALM\` - `jre\` (Temurin 25 JRE, unzipped, no installer), `app\bff.jar`, `spa\` (built SPA, served by the BFF as static files), `Secrets\`, `rbt-policy\`, `generator-runs\`, `logs\altalm.log` (Spring's rolling log), `run.ps1` |
| Start | Scheduled task `AltALM`: at boot, as SYSTEM, `run.ps1` restarts the JVM if it ever exits |
| Network | Firewall rule `AltALM (company LAN)`: TCP 8080 from `192.168.0.0/16` only - the same scope as the ADO UI's rule |
| Secrets | `C:\AltALM\Secrets\` holds `ALM_API_credentials.json` and `local.properties`; ACL is SYSTEM + Administrators only, nothing inherited. Copied once, with the user's approval; the redeploy script never touches them |

`run.ps1` (in `scripts/deploy/`) points every path at `C:\AltALM` on the command line, so `local.properties`
is used unchanged. The SPA is served from `spring.web.resources.static-locations=file:C:/AltALM/spa/` - same origin
as the API, so no CORS and the Origin/Host guard (D1) applies as designed.

**Redeploy** from a dev machine with the SSH alias set up: `scripts/deploy/redeploy.sh` - builds both halves,
stops the task and its JVM, copies the jar, SPA and `run.ps1`, starts the task and waits for health.

⚠️ Writes from the office go to every enrolled project under the one API user (R22). Two enrolled projects are
version-controlled, and a REST edit of a checked-in record there is untested (SESSION-STATE).
