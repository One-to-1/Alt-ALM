# probe-ota-baseline-capture.ps1 - probe 71: re-capture one SANDBOX baseline with CaptureAsync and poll its state.
# Also prints OTA's TDAPI_BASELINE_CAPTURING_STATE enum names from the local type library (no ALM contact for that).
#
#   C:\Windows\SysWOW64\WindowsPowerShell\v1.0\powershell.exe -ExecutionPolicy Bypass -File scripts\probe\probe-ota-baseline-capture.ps1 -LibraryId 1001 -BaselineId 1002

param([Parameter(Mandatory = $true)][int]$LibraryId, [Parameter(Mandatory = $true)][int]$BaselineId, [int]$Seconds = 120, [switch]$VerifyOnly)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;
using TYPEATTR = System.Runtime.InteropServices.ComTypes.TYPEATTR;
using VARDESC = System.Runtime.InteropServices.ComTypes.VARDESC;
public static class TlbEnums {
    [DllImport("oleaut32.dll", CharSet = CharSet.Unicode, PreserveSig = false)]
    static extern void LoadTypeLibEx(string file, int regKind, out ITypeLib lib);
    public static List<string> Values(string dll, string like) {
        var hits = new List<string>();
        ITypeLib lib; LoadTypeLibEx(dll, 2, out lib);
        for (int i = 0; i < lib.GetTypeInfoCount(); i++) {
            ITypeInfo ti; lib.GetTypeInfo(i, out ti);
            string tname, d1, d3; int d2; ti.GetDocumentation(-1, out tname, out d1, out d2, out d3);
            if (tname.IndexOf(like, StringComparison.OrdinalIgnoreCase) < 0) continue;
            IntPtr pAttr; ti.GetTypeAttr(out pAttr);
            var attr = (TYPEATTR)Marshal.PtrToStructure(pAttr, typeof(TYPEATTR));
            for (int v = 0; v < attr.cVars; v++) {
                IntPtr pv; ti.GetVarDesc(v, out pv);
                var vd = (VARDESC)Marshal.PtrToStructure(pv, typeof(VARDESC));
                string[] names = new string[1]; int got; ti.GetNames(vd.memid, names, 1, out got);
                object val = Marshal.GetObjectForNativeVariant(vd.desc.lpvarValue);
                hits.Add(tname + "." + names[0] + " = " + val);
                ti.ReleaseVarDesc(pv);
            }
            ti.ReleaseTypeAttr(pAttr);
        }
        return hits;
    }
}
'@
$dll = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'HP\ALM-Client') -Recurse -Filter OTAClient.dll | Select-Object -First 1
foreach ($line in ([TlbEnums]::Values($dll.FullName, 'BASELINE_CAPTURING') | Select-Object -Unique)) { Write-Host $line }

$cred = Get-Content (Join-Path $repoRoot 'Secrets\ALM_API_credentials.json') -Raw | ConvertFrom-Json
$url = ([string]$cred.alm_adress).TrimEnd('/'); if ($url -notmatch '/qcbin$') { $url += '/qcbin' }
$maskTerms = @($url, [string]$cred.api_key, [string]$cred.api_secret, [string]$cred.domain, [string]$cred.project, ([Uri]$url).Host) | Where-Object { $_ -and $_.Length -gt 2 }
function Mask([string]$s) { if ($null -eq $s) { return '' }; foreach ($t in $script:maskTerms) { $s = $s -replace [Regex]::Escape($t), 'REDACTED' }; return $s }
function Say([string]$s) { Write-Host (Mask $s) }
function Get-Prop($obj, [string]$name) { return $obj.GetType().InvokeMember($name, 'GetProperty', $null, $obj, @()) }
function Item($factory, $key) { return $factory.GetType().InvokeMember('Item', 'GetProperty', $null, $factory, @($key)) }
function Call($obj, [string]$name, $argv) { return $obj.GetType().InvokeMember($name, 'InvokeMethod', $null, $obj, $argv) }
function Err($e) { $x = $e.Exception; while ($x.InnerException) { $x = $x.InnerException }; return (Mask $x.Message) }
if ([IntPtr]::Size -ne 4) { Say 'must run in 32-bit PowerShell (SysWOW64)'; exit 1 }

$td = New-Object -ComObject TDApiOle80.TDConnection
try {
    $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
    $null = $td.Connect([string]$cred.domain, [string]$cred.project)
    $lib = Item (Get-Prop $td 'LibraryFactory') $LibraryId
    $bl = Item (Get-Prop $lib 'BaselineFactory') $BaselineId
    if (-not ([string](Get-Prop $bl 'Name')).StartsWith('ALTALM-')) { Say 'refused: not an ALTALM- baseline'; return }
    Say ('baseline ' + $BaselineId + ' state before=' + (Get-Prop $bl 'CaptureState'))
    # ALM's own pre-capture check (read-only): what the stock client runs before it captures.
    try {
        $v = Call $lib 'CreateBaselineVerification' @()
        $text = [string](Get-Prop $v 'ResultString')
        Say ('verification passed=' + (Get-Prop $v 'IsPassed') + ' files=' + [string](Get-Prop $v 'FilesList'))
        Say ('verification text (' + $text.Length + ' chars): ' + ($text -replace '\s+', ' ').Substring(0, [Math]::Min(600, $text.Length)))
    } catch { Say ('verification FAILED: ' + (Err $_)) }
    if ($VerifyOnly) { return }
    try { $r = Call $bl 'CaptureAsync' @(); Say ('CaptureAsync returned: ' + [string]$r) } catch { Say ('CaptureAsync FAILED: ' + (Err $_)) }
    $deadline = (Get-Date).AddSeconds($Seconds)
    do {
        Start-Sleep -Seconds 5
        $null = Call $bl 'Refresh' @()
        $state = Get-Prop $bl 'CaptureState'
        Say ('  state=' + $state)
    } while ($state -ne 3 -and (Get-Date) -lt $deadline)
}
catch { Say ('FAILED: ' + (Err $_)) }
finally {
    try { $null = $td.Disconnect() } catch {}
    try { $null = $td.Logout() } catch {}
    try { $null = $td.ReleaseConnection() } catch {}
}
