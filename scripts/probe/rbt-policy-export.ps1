# rbt-policy-export.ps1 - export one project's risk-based testing policy (#17-19). READ-ONLY.
#
# Alt-ALM's "Analyze" is a client-side lookup over four per-project tables that only OTA can read
# (probe 12): RiskCalculationMatrix, TestingPolicyMatrix, TestingLevelPercentage,
# TestingEffortForFCLevel. This reads them once and writes a JSON file the BFF loads
# (alt-alm.rbt.policy-dir). Run it again whenever a project admin changes the RBQM settings.
#
# Part 1 also prints the PARAMETER NAMES of those properties from the OTA type library, because the
# axis order of the two matrices is not in any reachable documentation (the OTA reference page for
# RBQM is a diagram image) - and the sandbox's risk matrix is symmetric, so behaviour cannot tell.
#
# CREATES NOTHING IN ALM. 32-bit Windows PowerShell 5.1 only:
#   C:\Windows\SysWOW64\WindowsPowerShell\v1.0\powershell.exe -File scripts\probe\rbt-policy-export.ps1 [-OutDir <dir>]
# The output file is named after the domain and project, so it lives OUTSIDE the repo by default.

param([string]$OutDir = (Join-Path $env:LOCALAPPDATA 'Alt-ALM\rbt-policy'))

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$cred = Get-Content (Join-Path $repoRoot 'Secrets\ALM_API_credentials.json') -Raw | ConvertFrom-Json
$url = ([string]$cred.alm_adress).TrimEnd('/'); if ($url -notmatch '/qcbin$') { $url += '/qcbin' }
$apiKey = [string]$cred.api_key; $apiSec = [string]$cred.api_secret
$domain = [string]$cred.domain;  $project = [string]$cred.project
$maskTerms = @($url, $apiKey, $apiSec, $domain, $project, ([Uri]$url).Host) | Where-Object { $_ -and $_.Length -gt 2 }
function Mask([string]$s) { if ($null -eq $s) { return '' }; foreach ($t in $maskTerms) { $s = $s -replace [Regex]::Escape($t), 'REDACTED' }; return $s }
function Say([string]$s) { Write-Host (Mask $s) }
function Get-Prop($obj, [string]$name) { return $obj.GetType().InvokeMember($name, 'GetProperty', $null, $obj, @()) }
function Get-PropArg($obj, [string]$name, $argv) { return $obj.GetType().InvokeMember($name, 'GetProperty', $null, $obj, $argv) }

if ([IntPtr]::Size -ne 4) { Say 'must run in 32-bit PowerShell (SysWOW64)'; exit 1 }

# ------------------------------------------------------------------ part 1: parameter names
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
                if (Array.IndexOf(wanted, names[0]) >= 0) {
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
Say "=== part 1: parameter names in the OTA type library ==="
$wanted = @('TestingPolicyMatrix','RiskCalculationMatrix','TestingLevelPercentage','TestingEffortForFCLevel',
            'TranslateBILevel','TranslateFPLevel','TranslateFCLevel','TranslateRiskLevel','TranslateTestingLevel',
            'TranslateBILevelToString','DisplayedTimeUnits')
foreach ($m in [TlbNames]::Members($dll.FullName, $wanted)) { Say ("  " + $m) }

# ------------------------------------------------------------------ part 2: the policy itself
Say ""
Say "=== part 2: the project's RBQM policy (read-only) ==="
$td = New-Object -ComObject TDApiOle80.TDConnection
try {
    $null = $td.InitConnectionWithApiKeyEx($url, $apiKey, $apiSec)
    $null = $td.Connect($domain, $project)
    $cust = Get-Prop $td 'Customization'
    try { $null = $cust.Load() } catch { }
    $rbt = Get-Prop $cust 'RBT'

    function Grid([string]$name) {
        $rows = @()
        for ($a = 1; $a -le 3; $a++) {
            $row = @()
            for ($b = 1; $b -le 3; $b++) { $row += [int](Get-PropArg $rbt $name @($a, $b)) }
            $rows += ,$row
        }
        return ,$rows
    }
    $policy = [ordered]@{
        format                = 'alt-alm.rbt-policy/1'
        capturedAt            = (Get-Date).ToUniversalTime().ToString('o')
        source                = 'OTA Customization.RBT'
        # Indices are 1-based and positional: element [a-1][b-1] is Property(a, b). Which axis is which
        # comes from part 1's parameter names, recorded below by whoever runs this.
        riskCalculationMatrix = (Grid 'RiskCalculationMatrix')
        testingPolicyMatrix   = (Grid 'TestingPolicyMatrix')
        testingLevelPercentage = @(1..4 | ForEach-Object { [int](Get-PropArg $rbt 'TestingLevelPercentage' @($_)) })
        testingEffortForFcLevel = @(1..3 | ForEach-Object { [double](Get-PropArg $rbt 'TestingEffortForFCLevel' @($_)) })
        displayedTimeUnits    = [string](Get-Prop $rbt 'DisplayedTimeUnits')
    }
    foreach ($k in $policy.Keys) { Say ("  {0,-24} {1}" -f $k, (($policy[$k] | ConvertTo-Json -Compress -Depth 5))) }

    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
    $file = Join-Path $OutDir (($domain + '__' + $project) -replace '[^A-Za-z0-9_.-]', '_') + '.json'
    $json = $policy | ConvertTo-Json -Depth 5
    [System.IO.File]::WriteAllText($file, $json, (New-Object System.Text.UTF8Encoding($false)))
    Say ""
    Say ("written: " + $file)
} catch {
    # Every failure goes through Mask: a COM error can carry the server URL (it did - the OTA/server
    # version mismatch message names wcomsrv.dll on the ALM host), and PowerShell would print it raw.
    Say ("FAILED: " + $_.Exception.Message)
    exit 1
} finally {
    try { $td.Disconnect() } catch { }
    try { $td.ReleaseConnection() } catch { }
}
