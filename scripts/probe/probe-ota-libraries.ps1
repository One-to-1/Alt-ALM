# probe-ota-libraries.ps1 - probe 68: Libraries and baselines over OTA (rail "Libraries"). READ-ONLY.
#
# Counts only, by ALIAS for enrolled projects (never names): libraries, baselines, and each factory's field names.
#
#   C:\Windows\SysWOW64\WindowsPowerShell1.0\powershell.exe -ExecutionPolicy Bypass -File scripts\probe\probe-ota-libraries.ps1

param()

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



$list = Get-Content (Join-Path $repoRoot 'Secrets\alm-read-projects.json') -Raw | ConvertFrom-Json
foreach ($p in $list.projects) { $maskTerms += [string]$p.name }
$first = $true
foreach ($p in $list.projects) {
    $td = New-Object -ComObject TDApiOle80.TDConnection
    try {
        $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
        $null = $td.Connect([string]$list.domain, [string]$p.name)
        $counts = @()
        foreach ($f in 'LibraryFactory', 'BaselineFactory', 'LibraryFolderFactory') {
            try {
                $factory = Get-Prop $td $f
                # Probe 71: PowerShell's .Count on the returned COM list read 0 for a factory that held a record; the
                # list's own Count property is the number. Probe 68's "0 everywhere" used .Count and is superseded.
                $list = Call $factory 'NewList' @('')
                $counts += "$f=" + [string](Get-Prop $list 'Count')
                if ($first) {
                    $names = @(); foreach ($fl in (Get-Prop $factory 'Fields')) { $names += [string](Get-Prop $fl 'Name') }
                    Say ("  fields $f : " + ($names -join ','))
                }
            } catch { $x = $_.Exception; while ($x.InnerException) { $x = $x.InnerException }; $counts += "$f=ERR(" + $x.Message + ")" }
        }
        $first = $false
        Say ("  " + $p.alias + ": " + ($counts -join ' '))
    } catch { $x = $_.Exception; while ($x.InnerException) { $x = $x.InnerException }; Say ("  " + $p.alias + " FAILED: " + $x.Message) }
    finally {
        try { $null = $td.Disconnect() } catch {}
        try { $null = $td.Logout() } catch {}
        try { $null = $td.ReleaseConnection() } catch {}
    }
}
