# probe-ota-library-create.ps1 - probe 71: create a library and a baseline in the SANDBOX over OTA (P7d, approved
# by the user 2026-12-03). Records are KEPT (no-deletion rule) and named ALTALM-PROBE-<timestamp>.
#
# Default is READ-ONLY: the root library folder, which tables can be library parts, field names, current counts.
# -Write creates: one library under the root folder, holding one library part (a sandbox test folder, -TestFolderId),
# then one baseline of it, captured. Every step prints before/after counts.
#
#   C:\Windows\SysWOW64\WindowsPowerShell\v1.0\powershell.exe -ExecutionPolicy Bypass -File scripts\probe\probe-ota-library-create.ps1 [-Write -TestFolderId N]

param([switch]$Write, [string]$TestFolderId = '', [string]$LibraryId = '', [switch]$SkipPart, [string[]]$PartTypes = @('TestFolder', 'ALL_LISTS'))

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$cred = Get-Content (Join-Path $repoRoot 'Secrets\ALM_API_credentials.json') -Raw | ConvertFrom-Json
$url = ([string]$cred.alm_adress).TrimEnd('/'); if ($url -notmatch '/qcbin$') { $url += '/qcbin' }
$maskTerms = @($url, [string]$cred.api_key, [string]$cred.api_secret, [string]$cred.domain, [string]$cred.project, ([Uri]$url).Host) | Where-Object { $_ -and $_.Length -gt 2 }
function Mask([string]$s) { if ($null -eq $s) { return '' }; foreach ($t in $script:maskTerms) { $s = $s -replace [Regex]::Escape($t), 'REDACTED' }; return $s }
function Say([string]$s) { Write-Host (Mask $s) }
function Get-Prop($obj, [string]$name) { return $obj.GetType().InvokeMember($name, 'GetProperty', $null, $obj, @()) }
function Set-Prop($obj, [string]$name, $value) { $null = $obj.GetType().InvokeMember($name, 'SetProperty', $null, $obj, @($value)) }
function Call($obj, [string]$name, $argv) { return $obj.GetType().InvokeMember($name, 'InvokeMethod', $null, $obj, $argv) }
function Err($e) { $x = $e.Exception; while ($x.InnerException) { $x = $x.InnerException }; return (Mask $x.Message) }
if ([IntPtr]::Size -ne 4) { Say 'must run in 32-bit PowerShell (SysWOW64)'; exit 1 }

function Count($factory) { try { $l = Call $factory 'NewList' @(''); if ($null -eq $l) { return 'null' }; return [string](Get-Prop $l 'Count') } catch { return ('ERR ' + (Err $_)) } }
# Probe 71: an unfiltered NewList('') on the connection's factories listed nothing even right after a create, so
# count through a filter too: every library with LIB_ID > 0, every baseline with BL_ID > 0.
function CountWhere($factory, [string]$field) {
    try { $f = Get-Prop $factory 'Filter'; $f.GetType().InvokeMember('Filter', 'SetProperty', $null, $f, @($field, '> 0')); $l = Call $f 'NewList' @(); return [string](Get-Prop $l 'Count') }
    catch { return ('ERR ' + (Err $_)) }
}
function FieldNames($factory) { $n = @(); foreach ($f in (Get-Prop $factory 'Fields')) { $n += [string](Get-Prop $f 'Name') }; return ($n -join ',') }

$td = New-Object -ComObject TDApiOle80.TDConnection
try {
    $null = $td.InitConnectionWithApiKeyEx($url, [string]$cred.api_key, [string]$cred.api_secret)
    $null = $td.Connect([string]$cred.domain, [string]$cred.project)
    Say ('connected to the sandbox: ' + (Get-Prop $td 'ProjectConnected'))

    $folders = Get-Prop $td 'LibraryFolderFactory'
    $root = Get-Prop $folders 'Root'
    Say ('root library folder: id=' + (Get-Prop $root 'ID') + ' name=' + (Get-Prop $root 'Name'))
    $libs = Get-Prop $root 'LibraryFactory'
    $allLibs = Get-Prop $td 'LibraryFactory'
    $baselines = Get-Prop $td 'BaselineFactory'
    try {
        $tables = Get-Prop $allLibs 'LibraryPartsEntitiesTables'; $t = @()
        foreach ($x in $tables) {
            $label = ''
            foreach ($pn in 'TableName', 'Name', 'EntityName', 'Value') { try { $label += $pn + '=' + [string](Get-Prop $x $pn) + ' ' } catch {} }
            $t += ('[' + $label.Trim() + ']')
        }
        Say ('library-part tables: ' + ($t -join ' '))
    } catch { Say ('library-part tables: ERR ' + (Err $_)) }
    Say ('LibraryFactory fields: ' + (FieldNames $allLibs))
    Say ('BaselineFactory fields: ' + (FieldNames $baselines))
    Say ('before: libraries(all)=' + (Count $allLibs) + ' libraries(root)=' + (Count $libs) + ' baselines=' + (Count $baselines) + ' | filtered: libraries=' + (CountWhere $allLibs 'LIB_ID') + ' baselines=' + (CountWhere $baselines 'BL_ID'))

    if (-not $Write) { Say 'read-only run; pass -Write -TestFolderId N to create'; return }
    $stamp = 'ALTALM-PROBE-' + (Get-Date -Format 'yyyyMMdd-HHmmss')
    if (-not $TestFolderId -and -not $SkipPart) {
        # 0. content to put in the library: a test folder holding one manual test (probe 8's recipe)
        $folder = $td.TreeManager.NodeByPath('Subject').AddNode($stamp)
        $folder.Post()
        $TestFolderId = [string]$folder.NodeID
        $test = $folder.TestFactory.AddItem([System.DBNull]::Value)
        $test.Name = ($stamp + '-TEST'); $test.Type = 'MANUAL'; $test.Post()
        Say ('test folder created: id=' + $TestFolderId + ', test id=' + $test.ID)
    }
    # 1. the library (or an existing one, -LibraryId)
    if ($LibraryId) {
        $lib = $allLibs.GetType().InvokeMember('Item', 'GetProperty', $null, $allLibs, @([int]$LibraryId))
        Say ('library read back: id=' + (Get-Prop $lib 'ID') + ' name-prefix-ok=' + ([string](Get-Prop $lib 'Name')).StartsWith('ALTALM-PROBE-') + ' type=' + (Get-Prop $lib 'LibType'))
    } else {
        $lib = Call $libs 'AddItem' @([System.DBNull]::Value)
        Set-Prop $lib 'Name' $stamp
        try { $null = Call $lib 'Post' @(); Say ('library posted: id=' + (Get-Prop $lib 'ID') + ' type=' + (Get-Prop $lib 'LibType')) }
        catch { Say ('library Post FAILED: ' + (Err $_)); throw }
    }

    $parts = Get-Prop $lib 'LibraryPartFactory'
    if (-not $SkipPart) {
    # 2. its content: one test folder
    Say ('LibraryPartFactory fields: ' + (FieldNames $parts) + ' canModify=' + (Get-Prop $parts 'CanModifyParts'))
    $part = Call $parts 'AddItem' @([System.DBNull]::Value)
    $posted = $false
    foreach ($type in $PartTypes) {
        if ($posted) { continue }
        try {
            Set-Prop $part 'Name' ($stamp + '-PART')
            Set-Prop $part 'EntityType' $type
            Set-Prop $part 'EntityKey' $TestFolderId
            $null = Call $part 'Post' @()
            Say ('library part posted with EntityType=' + $type + ': id=' + (Get-Prop $part 'ID'))
            $posted = $true
        } catch { Say ('library part with EntityType=' + $type + ' FAILED: ' + (Err $_)) }
    }
    Say ('after parts: parts=' + (Count $parts))

    }
    try { $v = Call $lib 'CreateBaselineVerification' @(); Say ('pre-capture verification passed=' + (Get-Prop $v 'IsPassed') + ': ' + ((([string](Get-Prop $v 'ResultString')) -replace '<[^>]+>', ' ') -replace '\s+', ' ')) } catch { Say ('verification FAILED: ' + (Err $_)) }
    # 3. a baseline, captured
    $bls = Get-Prop $lib 'BaselineFactory'
    $bl = Call $bls 'AddItem' @([System.DBNull]::Value)
    Set-Prop $bl 'Name' ($stamp + '-BL')
    Set-Prop $bl 'Description' 'Alt-ALM probe 71 baseline'
    try { $null = Call $bl 'Post' @(); Say ('baseline posted: id=' + (Get-Prop $bl 'ID') + ' state=' + (Get-Prop $bl 'CaptureState')) }
    catch { Say ('baseline Post FAILED: ' + (Err $_)) }
    try { $null = Call $bl 'Capture' @(); $null = Call $bl 'Refresh' @(); Say ('captured: state=' + (Get-Prop $bl 'CaptureState')) }
    catch { Say ('Capture FAILED: ' + (Err $_)) }
    try { $roots = Get-Prop $bl 'BaselineRootFactory'; Say ('baseline roots=' + (Count $roots) + ' fields: ' + (FieldNames $roots)) } catch { Say ('roots: ERR ' + (Err $_)) }

    Say ('after: libraries(all)=' + (Count $allLibs) + ' libraries(root)=' + (Count $libs) + ' baselines=' + (Count $baselines) + ' | filtered: libraries=' + (CountWhere $allLibs 'LIB_ID') + ' baselines=' + (CountWhere $baselines 'BL_ID') + ' | this library: baselines=' + (Count $bls) + ' parts=' + (Count $parts))
}
catch { Say ('FAILED: ' + (Err $_)) }
finally {
    try { $null = $td.Disconnect() } catch {}
    try { $null = $td.Logout() } catch {}
    try { $null = $td.ReleaseConnection() } catch {}
}
