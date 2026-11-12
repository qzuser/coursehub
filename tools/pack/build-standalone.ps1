# 打免安装版：icve-multi.exe（自带 Python 运行时）+ 一键刷课.exe + config.ini + 使用说明
#   用法： powershell -NoProfile -ExecutionPolicy Bypass -File tools\pack\build-standalone.ps1
param(
    [string]$Version = "1.0.0",
    [string]$Python = "",
    [switch]$NoSign
)
$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$build = Join-Path $root "build"
$dist  = Join-Path $root "dist"
$stage = Join-Path $build "stage\tools"
$log   = Join-Path $build "build.log"

Write-Host "== icve-multi 免安装版 v$Version ==" -ForegroundColor Cyan
if (Test-Path $build) { Remove-Item $build -Recurse -Force }
New-Item -ItemType Directory -Force -Path $stage, $dist | Out-Null
$global:Log = $log
"" | Set-Content $log -Encoding utf8

function Step([string]$text) { Write-Host "`n$text" -ForegroundColor Yellow; Add-Content $log "`n$text" }

function Run([string]$exe, [string[]]$argv) {
    $ErrorActionPreference = "Continue"
    & $exe @argv *> (Join-Path $build "call.log")
    $code = $LASTEXITCODE
    $ErrorActionPreference = "Stop"
    Get-Content (Join-Path $build "call.log") -ErrorAction SilentlyContinue |
        Add-Content $log
    if ($code -ne 0) { throw "$exe 退出码 $code（详见 $log）" }
}

# 找 Python
if (-not $Python) {
    foreach ($c in @(
        (Join-Path $root ".venv-icve\Scripts\python.exe"),
        (Join-Path $root "..\.venv-icve\Scripts\python.exe"),
        (Join-Path $root "..\.venv-zhs\Scripts\python.exe")
    )) { if (Test-Path $c) { $Python = (Resolve-Path $c).Path; break } }
}
if (-not $Python) {
    $cmd = Get-Command python -ErrorAction SilentlyContinue
    if ($cmd) { $Python = $cmd.Source }
}
if (-not $Python) { throw "找不到 Python，用 -Python <路径> 指定" }
Write-Host "  解释器：$Python"

Step "[1/5] 摆 tools\*.py 到临时目录"
Copy-Item (Join-Path $root "tools\*.py") $stage -Force
Write-Host "  -> $stage"

Step "[2/5] PyInstaller 打 icve-multi.exe"
Run $Python @(
    "-m", "PyInstaller", "--noconfirm", "--clean", "--onefile",
    "--name", "icve-multi",
    "--specpath", $build,
    "--distpath", $build,
    "--workpath", (Join-Path $build "work"),
    "--paths", $root,
    "--collect-submodules", "app",
    "--copy-metadata", "httpx",
    "--copy-metadata", "pycryptodome",
    "--add-data", "$stage;tools",
    (Join-Path $root "packaging\icve_main.py")
)
$exe = Join-Path $build "icve-multi.exe"
if (-not (Test-Path $exe)) { throw "没生成 $exe" }
Write-Host ("  -> {0:N1} MB" -f ((Get-Item $exe).Length / 1MB))

Step "[3/5] 编 一键刷课.exe（C# 启动器，坏了就回落到 .cmd）"
$csc = Join-Path $env:WINDIR "Microsoft.NET\Framework64\v4.0.30319\csc.exe"
$launcher = Join-Path $build "一键刷课.exe"
$launcherOk = $false
if (Test-Path $csc) {
    $cs = Join-Path $root "tools\launcher\IcveLauncher.cs"
    if (Test-Path $cs) {
        Run $csc @("/nologo", "/target:winexe", "/out:$launcher", $cs)
        $launcherOk = Test-Path $launcher
    }
}
if (-not $launcherOk) { Write-Host "  跳过（用 一键刷课.cmd 代替）" -ForegroundColor DarkYellow }

Step "[4/5] 攒目录"
$outName = "icve-multi-standalone-$Version"
$out = Join-Path $dist $outName
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $out | Out-Null
Copy-Item $exe (Join-Path $out "icve-multi.exe")
if ($launcherOk) { Copy-Item $launcher (Join-Path $out "一键刷课.exe") }
Copy-Item (Join-Path $root "一键刷课.cmd") $out
Copy-Item (Join-Path $root "config.ini") $out
Copy-Item (Join-Path $root "使用教程.md") $out
Copy-Item (Join-Path $root "README.md") $out
$note = @"
icve-multi 免安装版 v$Version

解压到任意目录，双击 一键刷课.exe（或 一键刷课.cmd）出菜单。
不需要装 Python、不需要 pip。

用法：
  1. 浏览器登录 https://www.icve.com.cn
  2. F12 -> Console -> localStorage.getItem('token')
  3. 菜单选 1，把那一整串粘进去
  4. 菜单选 2 看课，选 3 开刷

命令行也行：
  icve-multi.exe list
  icve-multi.exe run -c all --dry-run
  icve-multi.exe run -c 1

配置在同目录 config.ini（并发、间隔、风控都在里面）。
登录态、报告、日志会生成在 state\ 和 logs\，别连着目录发给别人。
"@
[System.IO.File]::WriteAllText((Join-Path $out "使用说明.txt"), $note, (New-Object System.Text.UTF8Encoding($true)))

Step "[5/5] 签名 + 压缩"
if (-not $NoSign) {
    foreach ($f in @("icve-multi.exe", "一键刷课.exe")) {
        $p = Join-Path $out $f
        if (-not (Test-Path $p)) { continue }
        try {
            $cert = Get-ChildItem Cert:\CurrentUser\My -CodeSigningCert |
                    Where-Object { $_.NotAfter -gt (Get-Date) } | Select-Object -First 1
            if ($cert) {
                $r = Set-AuthenticodeSignature -FilePath $p -Certificate $cert `
                     -TimestampServer "http://timestamp.digicert.com"
                Write-Host ("  {0}: {1}" -f $f, $r.Status)
            } else {
                Write-Host "  没有代码签名证书，跳过签名" -ForegroundColor DarkYellow
            }
        } catch { Write-Host ("  签名 {0} 失败：{1}" -f $f, $_.Exception.Message) -ForegroundColor DarkYellow }
    }
}
$zip = Join-Path $dist "$outName.zip"
if (Test-Path $zip) { Remove-Item $zip -Force }
Compress-Archive -Path $out -DestinationPath $zip
Write-Host ("`n完成：{0}（{1:N1} MB）" -f $zip, ((Get-Item $zip).Length / 1MB)) -ForegroundColor Green