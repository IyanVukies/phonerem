# Tes start di Windows sungguhan: apakah Toki/widget tampil di layar?
param([Parameter(Mandatory)][string]$Exe, [switch]$Baseline)
$ErrorActionPreference = "Stop"
Add-Type @"
using System; using System.Text; using System.Runtime.InteropServices;
public static class Win {
  public delegate bool Cb(IntPtr h, IntPtr l);
  [StructLayout(LayoutKind.Sequential)] public struct R { public int L, T, Rr, B; }
  [DllImport("user32.dll")] static extern bool EnumWindows(Cb c, IntPtr l);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint p);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out R r);
  [DllImport("user32.dll")] public static extern int GetSystemMetrics(int i);
  public static IntPtr Find(uint pid, string title) {
    IntPtr found = IntPtr.Zero;
    EnumWindows((h, l) => { uint p; GetWindowThreadProcessId(h, out p); var s = new StringBuilder(200); GetWindowText(h, s, 200);
      if (p == pid && s.ToString() == title) { found = h; return false; } return true; }, IntPtr.Zero);
    return found; }
}
"@
$cfg = "$env:APPDATA\id.tegariman.pengingat"; $run = "HKCU:\Software\Microsoft\Windows\CurrentVersion\Run", "HKLM:\Software\Microsoft\Windows\CurrentVersion\Run"
$script:bad = 0
function Check($name, $ok) { Write-Host ("{0}  {1}" -f $(if ($ok) { "OK   " } else { "GAGAL" }), $name); if (-not $ok) { $script:bad++ } }
function Kill-App { Get-Process timeloo -ErrorAction SilentlyContinue | Stop-Process -Force; Start-Sleep 3 }
function Seed($settings, $x) {
  Kill-App; New-Item $cfg -ItemType Directory -Force | Out-Null; Remove-Item "$cfg\*" -Recurse -Force -ErrorAction SilentlyContinue
  Set-Content "$cfg\settings.json" $settings
  Set-Content "$cfg\.window-state.json" "{""pet"":{""width"":210,""height"":170,""x"":$x,""y"":300,""prev_x"":0,""prev_y"":0,""maximized"":false,""visible"":true,""decorated"":true,""fullscreen"":false}}"
  Remove-ItemProperty $run -Name Timeloo -ErrorAction SilentlyContinue }
function Start-App([string[]]$a, $wait) { $script:p = if ($a) { Start-Process $Exe -ArgumentList $a -PassThru } else { Start-Process $Exe -PassThru }; Start-Sleep $wait }
function Shown($title) {
  $h = [Win]::Find($script:p.Id, $title); if ($h -eq [IntPtr]::Zero -or -not [Win]::IsWindowVisible($h)) { return $false }
  $r = New-Object Win+R; [void][Win]::GetWindowRect($h, [ref]$r); $cx = ($r.L + $r.Rr) / 2; $cy = ($r.T + $r.B) / 2
  Write-Host "       $title di ($($r.L), $($r.T)) $($r.Rr - $r.L)x$($r.B - $r.T)"
  return $cx -ge 0 -and $cy -ge 0 -and $cx -lt [Win]::GetSystemMetrics(0) -and $cy -lt [Win]::GetSystemMetrics(1) }
function HasRun { @($run | Where-Object { (Get-ItemProperty $_ -ErrorAction SilentlyContinue).Timeloo }).Count -gt 0 }

# persis seperti di laptop pengguna: Toki pernah di-"Sembunyikan", autostart hilang karena uninstall versi lama
$laptop = '{"ring":true,"widget":false,"pet":true,"first_run_done":true,"close_to_tray":true,"toki_scale":0.75,"pomo_alarm":true}'
Seed $laptop 300; Start-App @("--minimized") 25
if ($Baseline) { Check "0.9.2: bug terulang, Toki TIDAK tampil saat Windows mulai" (-not (Shown "Toki")); Check "0.9.2: autostart TIDAK dipulihkan" (-not (HasRun)); Kill-App; exit $script:bad }

Check "pengaturan lama: Toki tampil saat Windows mulai" (Shown "Toki")
Check "autostart dipasang lagi" (HasRun)
Get-Content "$cfg\start.log" | ForEach-Object { Write-Host "       $_" }
Check "halaman Toki hidup" ((Get-Content "$cfg\start.log" -Raw) -match "halaman pet siap")
[void][Win]::ShowWindow([Win]::Find($script:p.Id, "Toki"), 0); Start-Sleep 20
Check "disembunyikan pihak lain: muncul lagi sendiri" (Shown "Toki")
foreach ($i in 1..5) { Kill-App; Start-App @("--minimized") 12; Check "start ulang ke-$i" (Shown "Toki") }

$v1 = '{"widget":true,"pet":true,"first_run_done":true,"autostart":true,"surface_v":1}'
Seed $v1 300; Start-App @() 15; Check "dibuka manual: Toki tampil" (Shown "Toki")
Seed ($v1 -replace '"pet":true', '"pet":false') 300; Start-App @() 15; Check "dibuka manual: widget tampil" (Shown "Timeloo · Widget")
Seed $v1 9000; Start-App @("--minimized") 15; Check "posisi tersimpan di luar layar: tetap terlihat" (Shown "Toki")
Seed ($v1 -replace '"widget":true', '"widget":false' -replace '"autostart":true', '"autostart":false') 300; Start-App @("--minimized") 15
Check "dimatikan di Settings: tetap mati" (-not (Shown "Toki")); Check "autostart dimatikan: tidak dipasang lagi" (-not (HasRun))
Kill-App; Write-Host "--- start.log terakhir"; Get-Content "$cfg\start.log"
exit $script:bad
