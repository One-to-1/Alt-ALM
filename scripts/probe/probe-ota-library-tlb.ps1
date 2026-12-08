# probe-ota-library-tlb.ps1 - probe 71 step 1: what OTA's type library offers for libraries and baselines.
# NO ALM CONTACT: reads the local OTAClient.dll type library only.
#
#   C:\Windows\SysWOW64\WindowsPowerShell\v1.0\powershell.exe -ExecutionPolicy Bypass -File scripts\probe\probe-ota-library-tlb.ps1

param([string[]]$Types = @('Library', 'Baseline', 'LibraryFolder'), [string]$ListLike = '')

$ErrorActionPreference = 'Stop'

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;
using TYPEATTR = System.Runtime.InteropServices.ComTypes.TYPEATTR;
using FUNCDESC = System.Runtime.InteropServices.ComTypes.FUNCDESC;
public static class TlbTypes {
    [DllImport("oleaut32.dll", CharSet = CharSet.Unicode, PreserveSig = false)]
    static extern void LoadTypeLibEx(string file, int regKind, out ITypeLib lib);
    public static List<string> TypeNames(string dll, string like) {
        var hits = new List<string>();
        ITypeLib lib; LoadTypeLibEx(dll, 2, out lib);
        for (int i = 0; i < lib.GetTypeInfoCount(); i++) {
            ITypeInfo ti; lib.GetTypeInfo(i, out ti);
            string tname, d1, d3; int d2; ti.GetDocumentation(-1, out tname, out d1, out d2, out d3);
            if (tname.IndexOf(like, StringComparison.OrdinalIgnoreCase) >= 0) hits.Add(tname);
        }
        return hits;
    }
    public static List<string> Members(string dll, string[] typeNames) {
        var hits = new List<string>();
        ITypeLib lib; LoadTypeLibEx(dll, 2, out lib);
        int n = lib.GetTypeInfoCount();
        for (int i = 0; i < n; i++) {
            ITypeInfo ti; lib.GetTypeInfo(i, out ti);
            string tname, d1, d3; int d2; ti.GetDocumentation(-1, out tname, out d1, out d2, out d3);
            bool want = false;
            foreach (var w in typeNames) { if (string.Equals(tname, "I" + w, StringComparison.OrdinalIgnoreCase)) want = true; }
            if (!want) continue;
            IntPtr pAttr; ti.GetTypeAttr(out pAttr);
            var attr = (TYPEATTR)Marshal.PtrToStructure(pAttr, typeof(TYPEATTR));
            for (int f = 0; f < attr.cFuncs; f++) {
                IntPtr pf; ti.GetFuncDesc(f, out pf);
                var fd = (FUNCDESC)Marshal.PtrToStructure(pf, typeof(FUNCDESC));
                var names = new string[fd.cParams + 1]; int got;
                ti.GetNames(fd.memid, names, names.Length, out got);
                string doc, h; int ctx; string help;
                ti.GetDocumentation(fd.memid, out doc, out help, out ctx, out h);
                hits.Add(tname + "." + string.Join(", ", names, 0, got) + "  [" + fd.invkind + "]  " + (help ?? ""));
                ti.ReleaseFuncDesc(pf);
            }
            ti.ReleaseTypeAttr(pAttr);
        }
        return hits;
    }
}
'@

$dll = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'HP\ALM-Client') -Recurse -Filter OTAClient.dll | Select-Object -First 1
if (-not $dll) { Write-Host 'no deployed OTAClient.dll found'; exit 1 }
if ($ListLike) { [TlbTypes]::TypeNames($dll.FullName, $ListLike) | ForEach-Object { Write-Host $_ }; exit 0 }
$seen = @{}
foreach ($line in [TlbTypes]::Members($dll.FullName, $Types)) {
    if (-not $seen.ContainsKey($line)) { $seen[$line] = 1; Write-Host $line }
}
