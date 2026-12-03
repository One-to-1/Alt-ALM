# probe-ota-similar.ps1 - probe 59: how OTA finds similar defects (feasibility #108). READ-ONLY, SANDBOX ONLY.
#
# Part 1 prints every type-library member whose name contains "Similar" (signature + help string), so the call shape
# comes from the client itself rather than memory. Part 2 calls what part 1 found on sandbox defects and prints
# COUNTS, IDS and the COM type of what comes back - never a summary or description.
#
#   C:\Windows\SysWOW64\WindowsPowerShell\v1.0\powershell.exe -File scripts\probe\probe-ota-similar.ps1

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$cred = Get-Content (Join-Path $repoRoot 'Secrets\ALM_API_credentials.json') -Raw | ConvertFrom-Json
$url = ([string]$cred.alm_adress).TrimEnd('/'); if ($url -notmatch '/qcbin$') { $url += '/qcbin' }
$maskTerms = @($url, [string]$cred.api_key, [string]$cred.api_secret, [string]$cred.domain, [string]$cred.project, ([Uri]$url).Host) | Where-Object { $_ -and $_.Length -gt 2 }
function Mask([string]$s) { if ($null -eq $s) { return '' }; foreach ($t in $maskTerms) { $s = $s -replace [Regex]::Escape($t), 'REDACTED' }; return $s }
function Say([string]$s) { Write-Host (Mask $s) }
function Get-Prop($obj, [string]$name) { return $obj.GetType().InvokeMember($name, 'GetProperty', $null, $obj, @()) }
function Call($obj, [string]$name, $argv) { return $obj.GetType().InvokeMember($name, 'InvokeMethod', $null, $obj, $argv) }
if ([IntPtr]::Size -ne 4) { Say 'must run in 32-bit PowerShell (SysWOW64)'; exit 1 }

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;
using TYPEATTR = System.Runtime.InteropServices.ComTypes.TYPEATTR;
using FUNCDESC = System.Runtime.InteropServices.ComTypes.FUNCDESC;
public static class TlbNames {
    [DllImport("oleaut32.dll", CharSet = CharSet.Unicode, PreserveSig = false)]
    static extern void LoadTypeLibEx(string file, int regKind, out ITypeLib lib);
    public static List<string> Members(string dll, string[] wanted) {
        var hits = new List<string>();
        ITypeLib lib; LoadTypeLibEx(dll, 2, out lib);
        int n = lib.GetTypeInfoCount();
        for (int i = 0; i < n; i++) {
            ITypeInfo ti; lib.GetTypeInfo(i, out ti);
            IntPtr pAttr; ti.GetTypeAttr(out pAttr);
            var attr = (TYPEATTR)Marshal.PtrToStructure(pAttr, typeof(TYPEATTR));
            string tname, d1, d3; int d2; ti.GetDocumentation(-1, out tname, out d1, out d2, out d3);
            for (int f = 0; f < attr.cFuncs; f++) {
                IntPtr pf; ti.GetFuncDesc(f, out pf);
                var fd = (FUNCDESC)Marshal.PtrToStructure(pf, typeof(FUNCDESC));
                var names = new string[fd.cParams + 1]; int got;
                ti.GetNames(fd.memid, names, names.Length, out got);
                bool hit = false; foreach (var w in wanted) { if (names[0] != null && names[0].IndexOf(w, StringComparison.OrdinalIgnoreCase) >= 0) hit = true; } if (hit) {
                    string doc, h; int ctx; string help;
                    ti.GetDocumentation(fd.memid, out doc, out help, out ctx, out h);
                    hits.Add(tname + "." + string.Join(", ", names, 0, got) + "  [" + fd.invkind + "]  " + (help ?? ""));
                }
                ti.ReleaseFuncDesc(pf);
            }
            ti.ReleaseTypeAttr(pAttr);
        }
        return hits;
    }
}
'@

$dll = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'HP\ALM-Client') -Recurse -Filter OTAClient.dll | Select-Object -First 1
Say "=== part 1: type-library members named *Similar* (client $($dll.VersionInfo.FileVersion)) ==="
foreach ($m in [TlbNames]::Members($dll.FullName, @('Similar'))) { Say ("  " + $m) }

Say ""
Say "=== part 2: calls on sandbox defects (ids and counts only) ==="
$td = New-Object -ComObject TDApiOle80.TDConnection
try {
    $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
    $null = $td.Connect([string]$cred.domain, [string]$cred.project)
    $bf = Get-Prop $td 'BugFactory'
    $all = Call $bf 'NewList' @('')
    Say ("defects in sandbox: " + $all.Count)
    $n = 0
    foreach ($bug in $all) {
        if ($n -ge 3) { break }; $n++
        $id = Get-Prop $bug 'ID'
        foreach ($ratio in 10, 50, 90) {
            try {
                $res = Call $bug 'FindSimilarBugs' @($ratio)
                $ids = @(); $types = @{}
                foreach ($x in $res) { $types[($x.GetType().FullName + '/' + [Microsoft.VisualBasic.Information]::TypeName($x))] = 1; try { $ids += [string](Get-Prop $x 'ID') } catch { $ids += '?' } }
                Say ("  Bug($id).FindSimilarBugs($ratio): count=" + $res.Count + " ids=[" + ($ids -join ',') + "] itemTypes=" + (($types.Keys) -join ';'))
            } catch { Say ("  Bug($id).FindSimilarBugs($ratio) FAILED: " + $_.Exception.InnerException.Message + $_.Exception.Message) }
        }
        try {
            $summary = [string](Get-Prop $bug 'Summary')
            $res = Call $bf 'FindSimilarBugs' @($summary, 10)
            $ids = @(); foreach ($x in $res) { try { $ids += [string](Get-Prop $x 'ID') } catch { $ids += '?' } }
            Say ("  BugFactory.FindSimilarBugs(<summary of $id>, 10): count=" + $res.Count + " ids=[" + ($ids -join ',') + "]")
        } catch { Say ("  BugFactory.FindSimilarBugs FAILED: " + $_.Exception.InnerException.Message + $_.Exception.Message) }
    }
} catch {
    Say ("FAILED: " + $_.Exception.Message)
    exit 1
} finally {
    try { $td.Disconnect() } catch { }
    try { $td.ReleaseConnection() } catch { }
}
