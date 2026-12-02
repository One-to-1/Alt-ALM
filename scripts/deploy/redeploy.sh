#!/usr/bin/env bash
# Rebuilds Alt-ALM and redeploys it to the office server (SSH host alias `quicksync-server`, ~/.ssh/config).
# Layout on the server (set up 2026-12-02): C:\AltALM\{jre, app\bff.jar, spa\, Secrets\, rbt-policy\, logs\,
# generator-runs\, run.ps1}, scheduled task "AltALM" (at boot, SYSTEM), firewall rule "AltALM (company LAN)" on 8080.
# Secrets are NOT copied by this script - they are already on the server, locked to SYSTEM + Administrators.
#
#   scripts/deploy/redeploy.sh            # from the repo root
set -euo pipefail
HOST=${ALTALM_HOST:-quicksync-server}
cd "$(dirname "$0")/../.."

(cd bff && ./mvnw -q -DskipTests package)
(cd spa && npm run build >/dev/null)

ps() { # run PowerShell on the server without fighting cmd.exe quoting
  local b64; b64=$(printf '%s' "$1" | iconv -t UTF-16LE | base64 -w0)
  ssh "$HOST" "powershell -NoProfile -EncodedCommand $b64"
}

# Stop: the task, then any java still running from our JRE (the task stops its PowerShell, not its child).
ps "Stop-ScheduledTask -TaskName AltALM; Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { \$_.ExecutablePath -like 'C:\AltALM\*' } | ForEach-Object { Stop-Process -Id \$_.ProcessId -Force }"

scp -q bff/target/bff-*.jar "$HOST:/C:/AltALM/app/bff.jar"
ps "Remove-Item -Recurse -Force C:\AltALM\spa\*"
scp -q -r spa/dist/* "$HOST:/C:/AltALM/spa/"
scp -q scripts/deploy/run.ps1 "$HOST:/C:/AltALM/run.ps1"

ps "Start-ScheduledTask -TaskName AltALM; for (\$i = 0; \$i -lt 45; \$i++) { Start-Sleep 2; try { if ((Invoke-WebRequest -UseBasicParsing http://localhost:8080/actuator/health -TimeoutSec 3).StatusCode -eq 200) { 'healthy'; exit 0 } } catch {} }; 'NOT healthy - see C:\AltALM\logs\altalm.log'; exit 1"
