# Alt-ALM on this server: the BFF (Spring Boot) serving the built SPA from C:\AltALM\spa on port 8080.
# Started at boot by the scheduled task "AltALM" (SYSTEM); restarts the app if it ever exits.
$root = 'C:\AltALM'
$javaArgs = @(
  '-jar', "$root\app\bff.jar",
  '--server.port=8080',
  "--spring.config.additional-location=file:$root/Secrets/local.properties",
  "--alt-alm.alm.credentials-file=$root/Secrets/ALM_API_credentials.json",
  # Every project the API key can reach, as ALM lists it - a project created in ALM appears without a config edit
  # (user, 2026-12-22). The named list in local.properties stays: it is what the record generator may target.
  '--alt-alm.alm.discover-projects=true',
  "--alt-alm.generator.manifest-dir=$root/generator-runs",
  "--alt-alm.rbt.policy-dir=$root/rbt-policy",
  "--spring.web.resources.static-locations=file:$root/spa/",
  "--logging.file.name=$root/logs/altalm.log"
)
# The OTA sidecar (task "AltALM-OTA") - only when it is installed; without it the BFF answers 503 for OTA features.
if (Test-Path "$root\ota-sidecar\altalm-ota-sidecar.exe") {
  $javaArgs += '--alt-alm.ota.sidecar-url=http://127.0.0.1:8091'
}
while ($true) {
  & "$root\jre\bin\java.exe" @javaArgs *> $null
  Start-Sleep -Seconds 15
}
