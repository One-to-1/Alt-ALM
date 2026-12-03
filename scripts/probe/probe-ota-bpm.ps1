# probe-ota-bpm.ps1 - probe 67: Business Models over OTA (rail "Business Models"). READ-ONLY, SANDBOX ONLY.
#
# Counts only: models, elements, paths and links in the sandbox, and each factory's field names. With -AllEnrolled, the
# model / element / path counts of every project in Secrets/alm-read-projects.json, by ALIAS only (reads; never names).
#
#   C:\Windows\SysWOW64\WindowsPowerShell1.0\powershell.exe -ExecutionPolicy Bypass -File scripts\probe\probe-ota-bpm.ps1

param([switch]$AllEnrolled, [string]$ShapeOf = '')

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


if ($ShapeOf) {
    # SHAPES ONLY for one enrolled project, by alias: counts per element type/subtype, how many carry geometry, and the
    # POINTS format with every digit replaced by 9. No names, no text, no ids printed.
    $list = Get-Content (Join-Path $repoRoot 'Secrets\alm-read-projects.json') -Raw | ConvertFrom-Json
    foreach ($p in $list.projects) { $maskTerms += [string]$p.name }
    $p = $list.projects | Where-Object { $_.alias -eq $ShapeOf } | Select-Object -First 1
    $td = New-Object -ComObject TDApiOle80.TDConnection
    try {
        $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
        $null = $td.Connect([string]$list.domain, [string]$p.name)
        $types = @{}; $subs = @{}; $geo = 0; $pts = @{}; $vis = @{}; $flows = 0; $pooled = 0
        foreach ($e in (Call (Get-Prop $td 'BPModelElementFactory') 'NewList' @(''))) {
            $f = { param($n) $e.GetType().InvokeMember('Field', 'GetProperty', $null, $e, @($n)) }
            $t = [string](& $f 'BPME_ELEMENT_TYPE_ID'); $types[$t] = 1 + [int]$types[$t]
            $st = [string](& $f 'BPME_SUBTYPE_ID'); $subs["$t/$st"] = 1 + [int]$subs["$t/$st"]
            if ([string](& $f 'BPME_LOCATION_X') -ne '' -and [string](& $f 'BPME_WIDTH') -ne '') { $geo++ }
            $pt = [string](& $f 'BPME_POINTS'); if ($pt) { $k = ($pt -replace '[0-9]', '9'); if ($k.Length -gt 60) { $k = $k.Substring(0, 60) + '...' }; $pts[$k] = 1 + [int]$pts[$k] }
            $v = [string](& $f 'BPME_IS_VISIBLE'); $vis[$v] = 1 + [int]$vis[$v]
            if ([string](& $f 'BPME_SOURCE_GUID') -ne '') { $flows++ }
            if ([string](& $f 'BPME_LANE_GUID') -ne '' -or [string](& $f 'BPME_POOL_GUID') -ne '') { $pooled++ }
        }
        Say ("  " + $p.alias + " element types: " + (($types.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
        Say ("  type/subtype: " + (($subs.GetEnumerator() | Sort-Object Name | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
        Say ("  with x+width: $geo; with source (flows): $flows; in a pool/lane: $pooled; visible: " + (($vis.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
        Say ("  POINTS formats: " + (($pts.GetEnumerator() | Sort-Object Value -Descending | Select-Object -First 4 | ForEach-Object { "[$($_.Key)] x$($_.Value)" }) -join '  '))
        $m = Call (Get-Prop $td 'BPModelFactory') 'NewList' @('')
        $nots = @{}; foreach ($x in $m) { $n = [string]$x.GetType().InvokeMember('Field', 'GetProperty', $null, $x, @('BPMM_NOTATION')); $nots[$n] = 1 + [int]$nots[$n] }
        Say ("  model notations: " + (($nots.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
    } catch { Say ("  FAILED: " + $_.Exception.InnerException.Message + ' / ' + $_.Exception.Message) }
    finally {
        try { $null = $td.Disconnect() } catch {}
        try { $null = $td.Logout() } catch {}
        try { $null = $td.ReleaseConnection() } catch {}
    }
    exit 0
}

if ($AllEnrolled) {
    $list = Get-Content (Join-Path $repoRoot 'Secrets\alm-read-projects.json') -Raw | ConvertFrom-Json
    foreach ($p in $list.projects) { $maskTerms += [string]$p.name }
    foreach ($p in $list.projects) {
        $td = New-Object -ComObject TDApiOle80.TDConnection
        try {
            $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
            $null = $td.Connect([string]$list.domain, [string]$p.name)
            $counts = @()
            foreach ($f in 'BPModelFactory', 'BPModelElementFactory', 'BPModelPathFactory') { $counts += (Call (Get-Prop $td $f) 'NewList' @('')).Count }
            Say ("  " + $p.alias + ": models=" + $counts[0] + " elements=" + $counts[1] + " paths=" + $counts[2])
        } catch { Say ("  " + $p.alias + " FAILED: " + $_.Exception.InnerException.Message) }
        finally {
            try { $null = $td.Disconnect() } catch {}
            try { $null = $td.Logout() } catch {}
            try { $null = $td.ReleaseConnection() } catch {}
        }
    }
    exit 0
}

$td = New-Object -ComObject TDApiOle80.TDConnection
try {
    $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
    $null = $td.Connect([string]$cred.domain, [string]$cred.project)
    foreach ($f in 'BPModelFolderFactory', 'BPModelFactory', 'BPModelElementFactory', 'BPModelPathFactory', 'BPMLinkFactory') {
        try {
            $factory = Get-Prop $td $f
            $list = Call $factory 'NewList' @('')
            $names = @(); foreach ($fl in (Get-Prop $factory 'Fields')) { $names += [string](Get-Prop $fl 'Name') }
            Say ("  $f : " + $list.Count + " rows; fields: " + ($names -join ','))
        } catch { Say ("  $f FAILED: " + $_.Exception.InnerException.Message + ' / ' + $_.Exception.Message) }
    }
} catch {
    Say ("connect FAILED: " + $_.Exception.InnerException.Message + $_.Exception.Message)
} finally {
    try { $null = $td.Disconnect() } catch {}
    try { $null = $td.Logout() } catch {}
    try { $null = $td.ReleaseConnection() } catch {}
}
