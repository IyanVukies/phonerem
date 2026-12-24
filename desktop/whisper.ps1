# Ambil whisper-cli resmi (whisper.cpp, MIT) ke src-tauri/whisper sebelum `tauri build`. Versi dan sha256 dikunci.
# Rilis v1.9.3 ke atas tidak lagi menyertakan berkas Windows di tag versinya, jadi dipakai v1.9.2.
$ErrorActionPreference = "Stop"
$tag = "v1.9.2"; $sha = "49dcc16de826f20bd53d44f947a1ae49dfa81f86cad67a64d80820cb192d674a"
$out = Join-Path $PSScriptRoot "src-tauri/whisper"; $tmp = Join-Path ([IO.Path]::GetTempPath()) "timeloo-whisper"
Remove-Item $tmp -Recurse -Force -ErrorAction Ignore; New-Item $tmp -ItemType Directory | Out-Null
curl.exe -sSfL --retry 3 -o "$tmp/w.zip" "https://github.com/ggml-org/whisper.cpp/releases/download/$tag/whisper-bin-x64.zip"
if ($LASTEXITCODE) { throw "unduhan whisper.cpp gagal" }
$got = (Get-FileHash "$tmp/w.zip" -Algorithm SHA256).Hash.ToLower()
if ($got -ne $sha) { throw "sha256 whisper.cpp tidak cocok: $got" }
Expand-Archive "$tmp/w.zip" "$tmp/w"; $src = "$tmp/w/Release"
Get-ChildItem $out -Include *.exe, *.dll -Recurse | Remove-Item
Copy-Item "$src/whisper-cli.exe", "$src/whisper.dll", "$src/ggml.dll", "$src/ggml-base.dll", "$src/ggml-cpu-*.dll" $out
foreach ($v in "x64", "haswell", "alderlake") { if (-not (Test-Path "$out/ggml-cpu-$v.dll")) { throw "ggml-cpu-$v.dll tidak ada" } } # tanpa AVX512 harus tetap jalan

# Runtime C++ ikut dibawa (boleh didistribusikan), karena belum tentu ada di PC pengguna
$vs = & "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe" -latest -products * -property installationPath
$red = Get-ChildItem "$vs\VC\Redist\MSVC\14.*\x64" -Directory | Sort-Object { [version]$_.Parent.Name } | Select-Object -Last 1
foreach ($d in "msvcp140.dll", "vcruntime140.dll", "vcruntime140_1.dll", "vcomp140.dll") {
  Copy-Item (Get-ChildItem $red.FullName -Recurse -Filter $d | Select-Object -First 1).FullName $out }

# Semua yang diimpor harus ada di folder ini atau bagian dari Windows
$bin = Get-ChildItem "$vs\VC\Tools\MSVC\*\bin\Hostx64\x64\dumpbin.exe" | Select-Object -Last 1
$need = Get-ChildItem $out -Include *.exe, *.dll -Recurse | ForEach-Object { & $bin.FullName /nologo /dependents $_.FullName } | Where-Object { $_ -match '^\s+\S+\.dll\s*$' } | ForEach-Object { $_.Trim().ToLower() } | Sort-Object -Unique
$miss = $need | Where-Object { -not (Test-Path "$out/$_") -and $_ -notmatch '^(api-ms-win-|kernel32|advapi32|user32|shell32|ucrtbase|ntdll)' }
if ($miss) { throw "DLL kurang: $miss" }
Get-ChildItem $out | Format-Table Name, Length; "$tag cocok, {0:n1} MB" -f ((Get-ChildItem $out | Measure-Object Length -Sum).Sum / 1MB)
