# probe-ota-graphs.ps1 - probe 66: ALM's own Age / Progress / Trend graphs over OTA (#124/#125). READ-ONLY, SANDBOX ONLY.
#
# Building a graph reads; it writes nothing. Part 1 prints every type-library member named *Graph* (signature + help)
# so the call shape comes from the client, not memory. Part 2 builds graphs on the sandbox and prints their SHAPE:
# column/row counts, column and row names (status values and age/date buckets - sandbox data, ALM's own list values)
# and the cell numbers.
#
#   C:\Windows\SysWOW64\WindowsPowerShell1.0\powershell.exe -ExecutionPolicy Bypass -File scripts\probe\probe-ota-graphs.ps1 [part]

param([string]$Part = 'all')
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

function Show-Graph([string]$label, $g) {
    $cols = Get-Prop $g 'ColCount'; $rows = Get-Prop $g 'RowCount'
    Say ("  $label -> cols=$cols rows=$rows total=" + (Get-Prop $g 'GraphTotal'))
    $names = @(); for ($c = 0; $c -lt $cols; $c++) { $names += [string]$g.GetType().InvokeMember('ColName', 'GetProperty', $null, $g, @($c)) }
    Say ("    cols: " + ($names -join ' | '))
    for ($r = 0; $r -lt [Math]::Min($rows, 12); $r++) {
        $rn = [string]$g.GetType().InvokeMember('RowName', 'GetProperty', $null, $g, @($r))
        $cells = @(); for ($c = 0; $c -lt $cols; $c++) { $cells += [string]$g.GetType().InvokeMember('Data', 'GetProperty', $null, $g, @($c, $r)) }
        Say ("    row '$rn': " + ($cells -join ' '))
    }
    try { $sd = Get-Prop $g 'StartDate'; Say ("    StartDate: $sd") } catch {}
}

if ($Part -eq 'all' -or $Part -eq '1') {
    $dll = Get-ChildItem (Join-Path ${env:CommonProgramFiles(x86)} 'Mercury Interactive\TDAPIClient') -Filter OTAClient.dll -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $dll) { $dll = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'HP\ALM-Client') -Recurse -Filter OTAClient.dll | Select-Object -First 1 }
    Say "=== part 1: type-library members named *Graph* (client $($dll.VersionInfo.FileVersion)) ==="
    foreach ($m in [TlbNames]::Members($dll.FullName, @('Graph'))) { if ($m -match '^(IBugFactory|IReqFactory|ITestFactory|ITestSetFactory|IGraph|IRunFactory)') { Say ("  " + $m) } }
}

if ($Part -eq 'all' -or $Part -eq '2') {
    Say "=== part 2: graphs built on the sandbox ==="
    $td = New-Object -ComObject TDApiOle80.TDConnection
    $miss = [System.Reflection.Missing]::Value
    try {
        $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
        $null = $td.Connect([string]$cred.domain, [string]$cred.project)
        $bf = Get-Prop $td 'BugFactory'
        Say ("defects: " + (Call $bf 'NewList' @('')).Count)
        $flt = Get-Prop $bf 'Filter'
        $since = (Get-Date).AddMonths(-6)
        $tries = [ordered]@{
            "Age('',..,filter)" = @('BuildAgeGraph', @('', '', 0, 0, $flt))
            "Age(BG_SEVERITY,..,filter)" = @('BuildAgeGraph', @('BG_SEVERITY', '', 0, 0, $flt))
            "Age(status,..,filter)" = @('BuildAgeGraph', @('status', '', 0, 0, $flt))
            "Age(BG_STATUS,'',0,2,filter)" = @('BuildAgeGraph', @('BG_STATUS', '', 0, 2, $flt))
            "Age(BG_STATUS,'',30,0,filter)" = @('BuildAgeGraph', @('BG_STATUS', '', 30, 0, $flt))
            "Trend(BG_STATUS,'',0,filter,-6mo)" = @('BuildTrendGraph', @('BG_STATUS', '', 0, $flt, $since))
            "Progress(BG_STATUS,'',T,0,0,0,filter,-6mo)" = @('BuildProgressGraph', @('BG_STATUS', '', $true, 0, 0, 0, $flt, $since))
            "Progress(BG_STATUS,'',F,0,0,0,filter,-6mo)" = @('BuildProgressGraph', @('BG_STATUS', '', $false, 0, 0, 0, $flt, $since))
            "Progress(BG_STATUS,'',T,1,1,0,filter,-6mo)" = @('BuildProgressGraph', @('BG_STATUS', '', $true, 1, 1, 0, $flt, $since))
        }
        $hi = Get-Prop $bf 'Filter'
        $hi.GetType().InvokeMember('Filter', 'SetProperty', $null, $hi, @('BG_SEVERITY', '"3-High" Or "5-Urgent"'))
        $tries["Age(BG_SEVERITY) where severity 3-High Or 5-Urgent"] = @('BuildAgeGraph', @('BG_SEVERITY', '', 0, 0, $hi))
        foreach ($k in $tries.Keys) {
            $t = $tries[$k]
            try { Show-Graph $k (Call $bf $t[0] $t[1]) }
            catch { Say ("  $k FAILED: " + $_.Exception.InnerException.Message) }
        }
    } catch {
        Say ("connect FAILED: " + $_.Exception.InnerException.Message + $_.Exception.Message)
    } finally {
        try { $null = $td.Disconnect() } catch {}
        try { $null = $td.Logout() } catch {}
        try { $null = $td.ReleaseConnection() } catch {}
    }
}

if ($Part -eq '3') {
    Say "=== part 3: GraphBuilder.CreateGraphDefinition(MODULE_DEFECT=0, GRAPH_AGE=1) + SetPropertyByName ==="
    $td = New-Object -ComObject TDApiOle80.TDConnection
    try {
        $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
        $null = $td.Connect([string]$cred.domain, [string]$cred.project)
        $gb = Get-Prop $td 'GraphBuilder'
        foreach ($grouping in @('', 'All', 'SixMonth', 'OneWeek', 'OneMonth')) {
            try {
                $def = Call $gb 'CreateGraphDefinition' @(0, 1)
                $def.GetType().InvokeMember('Property', 'SetProperty', $null, $def, @(1, 'BG_SEVERITY'))
                if ($grouping) { $null = Call $def 'SetPropertyByName' @('AgeGrouping', $grouping) }
                try { Say ("  text: " + ([string](Get-Prop $def 'Text')).Substring(0, [Math]::Min(400, ([string](Get-Prop $def 'Text')).Length))) } catch { Say ("  text FAILED: " + $_.Exception.InnerException.Message) }
                Show-Graph "Age AgeGrouping='$grouping'" (Call $gb 'BuildGraph' @($def))
            } catch { Say ("  AgeGrouping='$grouping' FAILED: " + $_.Exception.InnerException.Message) }
        }
    } catch {
        Say ("connect FAILED: " + $_.Exception.InnerException.Message + $_.Exception.Message)
    } finally {
        try { $null = $td.Disconnect() } catch {}
        try { $null = $td.Logout() } catch {}
        try { $null = $td.ReleaseConnection() } catch {}
    }
}

if ($Part -eq '4') {
    Say "=== part 4: GraphBuilder PROGRESS(2) / TREND(3) per module, GROUP_BY(1), START_DATE(3) = today-7 ==="
    $td = New-Object -ComObject TDApiOle80.TDConnection
    try {
        $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
        $null = $td.Connect([string]$cred.domain, [string]$cred.project)
        $gb = Get-Prop $td 'GraphBuilder'
        $since = (Get-Date).Date.AddDays(-7)
        $mods = @(@(0, 'BG_SEVERITY'), @(3, 'RQ_REQ_STATUS'), @(1, 'TS_STATUS'), @(2, 'TC_STATUS'))
        foreach ($type in 2, 3) {
            foreach ($m in $mods) {
                try {
                    $def = Call $gb 'CreateGraphDefinition' @($m[0], $type)
                    $def.GetType().InvokeMember('Property', 'SetProperty', $null, $def, @(1, $m[1]))
                    $def.GetType().InvokeMember('Property', 'SetProperty', $null, $def, @(3, $since))
                    $g = Call $gb 'BuildGraph' @($def)
                    $rows = Get-Prop $g 'RowCount'
                    $names = @(); for ($r = 0; $r -lt $rows; $r++) { $names += [string]$g.GetType().InvokeMember('RowName', 'GetProperty', $null, $g, @($r)) }
                    Say ("  type=$type module=$($m[0]) $($m[1]): rows=$rows cols=" + (Get-Prop $g 'ColCount') + " start=" + (Get-Prop $g 'StartDate') + " rowNames=" + ($names -join ','))
                    Show-Graph "    detail" $g
                } catch { Say ("  type=$type module=$($m[0]) FAILED: " + $_.Exception.InnerException.Message) }
            }
        }
    } catch {
        Say ("connect FAILED: " + $_.Exception.InnerException.Message + $_.Exception.Message)
    } finally {
        try { $null = $td.Disconnect() } catch {}
        try { $null = $td.Logout() } catch {}
        try { $null = $td.ReleaseConnection() } catch {}
    }
}

if ($Part -eq '5') {
    Say "=== part 5: a condition on the GraphBuilder definition's own Filter, per module (PROGRESS, today-7) ==="
    $td = New-Object -ComObject TDApiOle80.TDConnection
    try {
        $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
        $null = $td.Connect([string]$cred.domain, [string]$cred.project)
        $gb = Get-Prop $td 'GraphBuilder'
        $since = (Get-Date).Date.AddDays(-7)
        $mods = @(@(0, 'BG_SEVERITY', '"3-High"', 'BugFactory'), @(3, 'RQ_REQ_STATUS', '"Not Covered"', 'ReqFactory'),
                  @(1, 'TS_STATUS', 'Design', 'TestFactory'), @(2, 'TC_STATUS', 'Passed', 'TSTestFactory'))
        foreach ($m in $mods) {
            try {
                $def = Call $gb 'CreateGraphDefinition' @($m[0], 2)
                $def.GetType().InvokeMember('Property', 'SetProperty', $null, $def, @(1, $m[1]))
                $def.GetType().InvokeMember('Property', 'SetProperty', $null, $def, @(3, $since))
                $f = Get-Prop (Get-Prop $td $m[3]) 'Filter'
                Say ("  module=$($m[0]) filter from TDConnection.$($m[3])")
                $f.GetType().InvokeMember('Filter', 'SetProperty', $null, $f, @($m[1], $m[2]))
                $def.GetType().InvokeMember('Filter', 'SetProperty', $null, $def, @($f))
                $g = Call $gb 'BuildGraph' @($def)
                $cols = @(); for ($c = 0; $c -lt (Get-Prop $g 'ColCount'); $c++) { $cols += [string]$g.GetType().InvokeMember('ColName', 'GetProperty', $null, $g, @($c)) }
                Say ("    where $($m[1]) = $($m[2]) -> cols=" + ($cols -join ' | ') + " total=" + (Get-Prop $g 'GraphTotal'))
            } catch { Say ("  module=$($m[0]) FAILED: " + $_.Exception.InnerException.Message + ' / ' + $_.Exception.Message) }
        }
    } catch {
        Say ("connect FAILED: " + $_.Exception.InnerException.Message + $_.Exception.Message)
    } finally {
        try { $null = $td.Disconnect() } catch {}
        try { $null = $td.Logout() } catch {}
        try { $null = $td.ReleaseConnection() } catch {}
    }
}
