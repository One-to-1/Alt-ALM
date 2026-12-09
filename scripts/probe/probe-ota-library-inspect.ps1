# probe-ota-library-inspect.ps1 - probe 71: READ-ONLY view of the sandbox's libraries over OTA - each library's
# parts, baselines and baseline roots. Names are printed only when they carry the ALTALM- prefix (sandbox records
# this project made); anything else is counted, never named.
#
#   C:\Windows\SysWOW64\WindowsPowerShell\v1.0\powershell.exe -ExecutionPolicy Bypass -File scripts\probe\probe-ota-library-inspect.ps1

param([switch]$FieldNames)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$cred = Get-Content (Join-Path $repoRoot 'Secrets\ALM_API_credentials.json') -Raw | ConvertFrom-Json
$url = ([string]$cred.alm_adress).TrimEnd('/'); if ($url -notmatch '/qcbin$') { $url += '/qcbin' }
$maskTerms = @($url, [string]$cred.api_key, [string]$cred.api_secret, [string]$cred.domain, [string]$cred.project, ([Uri]$url).Host) | Where-Object { $_ -and $_.Length -gt 2 }
function Mask([string]$s) { if ($null -eq $s) { return '' }; foreach ($t in $script:maskTerms) { $s = $s -replace [Regex]::Escape($t), 'REDACTED' }; return $s }
function Say([string]$s) { Write-Host (Mask $s) }
function Get-Prop($obj, [string]$name) { return $obj.GetType().InvokeMember($name, 'GetProperty', $null, $obj, @()) }
function Get-Field($obj, [string]$name) { return [string]$obj.GetType().InvokeMember('Field', 'GetProperty', $null, $obj, @($name)) }
function Call($obj, [string]$name, $argv) { return $obj.GetType().InvokeMember($name, 'InvokeMethod', $null, $obj, $argv) }
function Err($e) { $x = $e.Exception; while ($x.InnerException) { $x = $x.InnerException }; return (Mask $x.Message) }
function Shown([string]$name) { if ($name.StartsWith('ALTALM-')) { return $name }; return '<not ours>' }
function FieldList($factory) { $n = @(); foreach ($f in (Get-Prop $factory 'Fields')) { $n += [string](Get-Prop $f 'Name') }; return ($n -join ',') }
# Probe 71: an unfiltered LibraryPartFactory.NewList('') lists another library's part, so the parts printed below are
# NOT trustworthy per library. Filtering through TDFilter hung this 32-bit PowerShell host; the sidecar's GET /libraries
# (C#) filters on LIBPRT_LIB_ID / BL_LIB_ID and is the reliable read.
function Items($factory) { $l = Call $factory 'NewList' @(''); $out = @(); foreach ($x in $l) { $out += $x }; return $out }
if ([IntPtr]::Size -ne 4) { Say 'must run in 32-bit PowerShell (SysWOW64)'; exit 1 }

$td = New-Object -ComObject TDApiOle80.TDConnection
try {
    $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
    $null = $td.Connect([string]$cred.domain, [string]$cred.project)
    if ($FieldNames) {
        # Schema only (field names), no values: what a read-only Libraries view can show.
        Say ('LibraryFolderFactory: ' + (FieldList (Get-Prop $td 'LibraryFolderFactory')))
        Say ('LibraryFactory: ' + (FieldList (Get-Prop $td 'LibraryFactory')))
        Say ('BaselineFactory: ' + (FieldList (Get-Prop $td 'BaselineFactory')))
        $first = @(Items (Get-Prop $td 'LibraryFactory'))[0]
        if ($first) {
            Say ('LibraryPartFactory: ' + (FieldList (Get-Prop $first 'LibraryPartFactory')))
            $b = @(Items (Get-Prop $first 'BaselineFactory'))[0]
            if ($b) { Say ('BaselineRootFactory: ' + (FieldList (Get-Prop $b 'BaselineRootFactory'))) }
        }
        $folders = @(Items (Get-Prop $td 'LibraryFolderFactory'))
        Say ('library folders listed: ' + $folders.Count)
        foreach ($f in $folders) { Say ('  folder id=' + (Get-Prop $f 'ID') + ' name=' + (Shown ([string](Get-Prop $f 'Name'))) + ' parent=' + (Get-Field $f 'LIBFOL_PARENT_ID')) }
    }
    foreach ($lib in (Items (Get-Prop $td 'LibraryFactory'))) {
        Say ('library id=' + (Get-Prop $lib 'ID') + ' name=' + (Shown ([string](Get-Prop $lib 'Name'))) + ' type=' + (Get-Prop $lib 'LibType') + ' parent=' + (Get-Field $lib 'LIB_PARENT_ID') + ' created=' + (Get-Field $lib 'LIB_CREATION_DATE'))
        foreach ($p in (Items (Get-Prop $lib 'LibraryPartFactory'))) {
            Say ('  part id=' + (Get-Prop $p 'ID') + ' name=' + (Shown ([string](Get-Prop $p 'Name'))) + ' entity=' + (Get-Field $p 'LIBPRT_ROOT_ENTITY') + ' key=' + (Get-Field $p 'LIBPRT_ROOT_KEY') + ' filter=' + ((Get-Field $p 'LIBPRT_ROOT_FILTER').Length) + ' chars')
        }
        foreach ($b in (Items (Get-Prop $lib 'BaselineFactory'))) {
            Say ('  baseline id=' + (Get-Prop $b 'ID') + ' name=' + (Shown ([string](Get-Prop $b 'Name'))) + ' state=' + (Get-Prop $b 'CaptureState') + ' repoCaptured=' + (Get-Field $b 'BL_IS_REPOSITORY_CAPTURED') + ' created=' + (Get-Field $b 'BL_CREATION_DATE'))
            foreach ($r in (Items (Get-Prop $b 'BaselineRootFactory'))) {
                Say ('    root id=' + (Get-Prop $r 'ID') + ' entity=' + (Get-Field $r 'BLR_ROOT_ENTITY') + ' key=' + (Get-Field $r 'BLR_ROOT_KEY') + ' obsolete=' + (Get-Field $r 'BLR_IS_OBSOLETE'))
            }
        }
    }
    Say ('baselines on the connection: ' + (@(Items (Get-Prop $td 'BaselineFactory'))).Count)
}
catch { Say ('FAILED: ' + (Err $_)) }
finally {
    try { $null = $td.Disconnect() } catch {}
    try { $null = $td.Logout() } catch {}
    try { $null = $td.ReleaseConnection() } catch {}
}
