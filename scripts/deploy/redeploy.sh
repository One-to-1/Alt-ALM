#!/usr/bin/env bash
# Rebuilds Alt-ALM and redeploys it to the office server (SSH host alias `quicksync-server`, ~/.ssh/config).
# Layout on the server (set up 2026-12-02): C:\AltALM\{jre, app\bff.jar, spa\, Secrets\, rbt-policy\, logs\,
# generator-runs\, run.ps1}, scheduled task "AltALM" (at boot, SYSTEM), firewall rule "AltALM (company LAN)" on 8080.
# Since 2026-12-03 also C:\AltALM\{ota-sidecar\, run-ota.ps1} and task "AltALM-OTA" (at boot, SYSTEM; registered here
# on first run). The sidecar listens on loopback 8091 only - no firewall rule, nothing outside the machine reaches it.
# Secrets are NOT copied by this script - they are already on the server, locked to SYSTEM + Administrators.
#
#   scripts/deploy/redeploy.sh            # from the repo root
set -euo pipefail
HOST=${ALTALM_HOST:-quicksync-server}
cd "$(dirname "$0")/../.."

(cd bff && ./mvnw -q -DskipTests package)
(cd spa && npm run build >/dev/null)
# A shell opened from VS Code carries the C# Dev Kit's MSBuild hooks, which fail this build (MSB4062: its task wants a
# newer System.Runtime than this SDK has). They are the editor's, not the project's, so the build runs without them.
env -u CustomAfterMicrosoftCommonTargets -u CustomAfterMicrosoftCommonCrossTargetingTargets -u EnableProjectDataOnBuild   dotnet build ota-sidecar -c Release -nologo -v q >/dev/null || { echo 'OTA sidecar build FAILED - run: dotnet build ota-sidecar -c Release' >&2; exit 1; }

ps() { # run PowerShell on the server without fighting cmd.exe quoting
  local b64; b64=$(printf '%s' "$1" | iconv -t UTF-16LE | base64 -w0)
  ssh "$HOST" "powershell -NoProfile -EncodedCommand $b64"
}

# Stop: the task, then any java still running from our JRE (the task stops its PowerShell, not its child).
# Same for the sidecar: its task, then the exe (a running exe cannot be overwritten).
ps "Stop-ScheduledTask -TaskName AltALM; Stop-ScheduledTask -TaskName AltALM-OTA -ErrorAction SilentlyContinue; Get-CimInstance Win32_Process | Where-Object { \$_.ExecutablePath -like 'C:\AltALM\*' } | ForEach-Object { Stop-Process -Id \$_.ProcessId -Force }"

scp -q bff/target/bff-*.jar "$HOST:/C:/AltALM/app/bff.jar"
ps "Remove-Item -Recurse -Force C:\AltALM\spa\*"
scp -q -r spa/dist/* "$HOST:/C:/AltALM/spa/"
scp -q scripts/deploy/run.ps1 "$HOST:/C:/AltALM/run.ps1"
ps "New-Item -ItemType Directory -Force C:\AltALM\ota-sidecar | Out-Null"
scp -q ota-sidecar/bin/Release/net48/altalm-ota-sidecar.exe ota-sidecar/bin/Release/net48/altalm-ota-sidecar.exe.config "$HOST:/C:/AltALM/ota-sidecar/"
scp -q scripts/deploy/run-ota.ps1 "$HOST:/C:/AltALM/run-ota.ps1"
ps "if (-not (Get-ScheduledTask -TaskName AltALM-OTA -ErrorAction SilentlyContinue)) { Register-ScheduledTask -TaskName AltALM-OTA -Action (New-ScheduledTaskAction -Execute powershell.exe -Argument '-NoProfile -ExecutionPolicy Bypass -File C:\AltALM\run-ota.ps1') -Trigger (New-ScheduledTaskTrigger -AtStartup) -Principal (New-ScheduledTaskPrincipal -UserId SYSTEM -LogonType ServiceAccount -RunLevel Highest) -Settings (New-ScheduledTaskSettingsSet -ExecutionTimeLimit 0 -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)) | Out-Null; 'registered AltALM-OTA' }; Start-ScheduledTask -TaskName AltALM-OTA; for (\$i = 0; \$i -lt 15; \$i++) { Start-Sleep 2; try { \$h = Invoke-RestMethod http://localhost:8091/health -TimeoutSec 3; 'sidecar ' + \$h.status + ', ' + \$h.bits + '-bit, OTA registered: ' + \$h.otaRegistered; exit 0 } catch {} }; 'sidecar NOT answering - see C:\AltALM\logs\ota-sidecar.log'; exit 1"

ps "Start-ScheduledTask -TaskName AltALM; for (\$i = 0; \$i -lt 45; \$i++) { Start-Sleep 2; try { if ((Invoke-WebRequest -UseBasicParsing http://localhost:8080/actuator/health -TimeoutSec 3).StatusCode -eq 200) { 'healthy'; exit 0 } } catch {} }; 'NOT healthy - see C:\AltALM\logs\altalm.log'; exit 1"
