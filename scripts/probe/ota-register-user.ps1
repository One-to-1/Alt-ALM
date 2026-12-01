# ota-register-user.ps1 - register ALM's deployed OTA client for the CURRENT Windows user. No admin.
#
# Why: OTA only works with ALM's own deployed, version-matched client
# (%LOCALAPPDATA%\HP\ALM-Client\<version>\OTAClient.dll - see the alm-ota-access memory). The machine-wide
# registration on this box points at a Program Files copy that no longer exists, so New-Object fails
# with 0x8007007E "module could not be found". A per-user registration overrides it, but it lives in
# the user's hive: after the Windows user changed (2026-11) it was simply gone.
#
# How: the DLL's own DllRegisterServer, run with HKEY_CLASSES_ROOT redirected to
# HKCU\Software\Classes (RegOverridePredefKey) - so it writes exactly the keys it would write machine-wide,
# typelib included, but only for this user. Must run 32-bit: WOW64 redirects a 32-bit process's
# registry view, and the COM keys must land where a 32-bit client looks for them.
#
#   C:\Windows\SysWOW64\WindowsPowerShell\v1.0\powershell.exe -File scripts\probe\ota-register-user.ps1
# Undo: delete the keys it reports, or re-run with -Unregister.

param([switch]$Unregister)
$ErrorActionPreference = 'Stop'
if ([IntPtr]::Size -ne 4) { Write-Host 'must run in 32-bit PowerShell (SysWOW64)'; exit 1 }

$dll = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'HP\ALM-Client') -Recurse -Filter OTAClient.dll |
       Sort-Object { $_.Directory.Name } -Descending | Select-Object -First 1
if (-not $dll) { Write-Host 'no deployed ALM client under %LOCALAPPDATA%\HP\ALM-Client - open ALM once in a browser to deploy it'; exit 1 }

Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class PerUserCom {
    [DllImport("advapi32.dll")] static extern int RegOpenKeyEx(UIntPtr hKey, string sub, int opt, int sam, out UIntPtr res);
    [DllImport("advapi32.dll")] static extern int RegOverridePredefKey(UIntPtr hKey, UIntPtr hNew);
    [DllImport("advapi32.dll")] static extern int RegCloseKey(UIntPtr hKey);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)] static extern IntPtr LoadLibrary(string path);
    [DllImport("kernel32.dll", CharSet = CharSet.Ansi)] static extern IntPtr GetProcAddress(IntPtr mod, string name);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int RegFn();
    [DllImport("oleaut32.dll", CharSet = CharSet.Unicode)] static extern int LoadTypeLibEx(string file, int kind, out IntPtr lib);
    [DllImport("oleaut32.dll", CharSet = CharSet.Unicode)] static extern int RegisterTypeLibForUser(IntPtr lib, string path, string help);
    [DllImport("oleaut32.dll", CharSet = CharSet.Unicode)] static extern int UnRegisterTypeLibForUser(ref Guid lib, short maj, short min, int lcid, int sys);
    /** DllRegisterServer cannot write the typelib per-user (TYPE_E_REGISTRYACCESS); this can. */
    public static int TypeLib(string dll) {
        IntPtr lib; int rc = LoadTypeLibEx(dll, 0 /*REGKIND_NONE*/, out lib);
        if (rc != 0) return rc;
        try { return RegisterTypeLibForUser(lib, dll, System.IO.Path.GetDirectoryName(dll)); }
        finally { Marshal.Release(lib); }
    }
    static readonly UIntPtr HKCR = new UIntPtr(0x80000000u), HKCU = new UIntPtr(0x80000001u);
    public static int Run(string dll, string fn) {
        UIntPtr classes;
        int rc = RegOpenKeyEx(HKCU, @"Software\Classes", 0, 0xF003F /*KEY_ALL_ACCESS*/, out classes);
        if (rc != 0) return rc;
        try {
            rc = RegOverridePredefKey(HKCR, classes);
            if (rc != 0) return rc;
            IntPtr mod = LoadLibrary(dll);
            if (mod == IntPtr.Zero) return Marshal.GetLastWin32Error();
            IntPtr p = GetProcAddress(mod, fn);
            if (p == IntPtr.Zero) return -1;
            return ((RegFn)Marshal.GetDelegateForFunctionPointer(p, typeof(RegFn)))();
        } finally {
            RegOverridePredefKey(HKCR, UIntPtr.Zero);
            RegCloseKey(classes);
        }
    }
}
'@

$fn = if ($Unregister) { 'DllUnregisterServer' } else { 'DllRegisterServer' }
# The client's dependencies sit beside it; load from its own folder.
Push-Location $dll.Directory.FullName
try { $hr = [PerUserCom]::Run($dll.FullName, $fn) } finally { Pop-Location }
Write-Host ("{0} on {1}\OTAClient.dll -> 0x{2:X8}" -f $fn, $dll.Directory.Name, $hr)
if (-not $Unregister) {
    # 0x8002801C above is the typelib half failing; OTA calls then fail TYPE_E_CANTLOADLIBRARY.
    Write-Host ("RegisterTypeLibForUser -> 0x{0:X8}" -f [PerUserCom]::TypeLib($dll.FullName))
}

$clsid = '{C5CBD7B2-490C-45F5-8C40-B8C3D108E6D7}'   # TDApiOle80.TDConnection
$k = "HKCU:\Software\Classes\CLSID\$clsid\InprocServer32"
if (Test-Path $k) { Write-Host ('per-user TDConnection -> ' + (((Get-ItemProperty $k).'(default)') -replace '(?i)C:\\Users\\[^\\]+', 'C:\Users\<user>')) }
else { Write-Host 'per-user TDConnection key: (none)' }
if (-not $Unregister) {
    try { $null = New-Object -ComObject TDApiOle80.TDConnection; Write-Host 'TDConnection instantiates: OK' }
    catch { Write-Host ('TDConnection instantiates: FAILED ' + $_.Exception.Message) }
}
