# The OTA sidecar on this server (ADR 0003): loopback port 8091, for the BFF on the same machine only.
# Started at boot by the scheduled task "AltALM-OTA" (SYSTEM); restarts the sidecar if it ever exits.
# Needs the OTA client registered machine-wide (it is: TDAPIClient 20.00.0.174, matching the ALM server).
$root = 'C:\AltALM'
$sidecarArgs = @(
  '--credentials', "$root\Secrets\ALM_API_credentials.json",
  '--policy-dir', "$root\rbt-policy",
  '--port', '8091'
)
while ($true) {
  # Its output is one start line plus masked failure messages - safe to keep.
  & "$root\ota-sidecar\altalm-ota-sidecar.exe" @sidecarArgs *>> "$root\logs\ota-sidecar.log"
  Start-Sleep -Seconds 15
}
