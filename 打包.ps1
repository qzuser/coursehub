# CourseHub 桌面版打包脚本（一键重建 dist）
# 用法：右键"使用 PowerShell 运行"，或 powershell -ExecutionPolicy Bypass -File 打包.ps1
$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = 'D:\Java\jdk-21'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"

$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$desk = Join-Path $proj 'desktop'
$dist = Join-Path $proj 'dist'
$appimg = Join-Path $desk 'build\compose\binaries\main\app\刷课中枢'

Write-Host '=== 1/4 构建 app-image + 安装包 ==='
New-Item -ItemType Directory -Force -Path (Join-Path $desk 'build\wix311') | Out-Null
Push-Location $desk
cmd /c "gradlew.bat createDistributable packageExe -x downloadWix -x unzipWix --no-daemon --console=plain"
if ($LASTEXITCODE -ne 0) { Pop-Location; throw '构建失败' }
Pop-Location

Write-Host '=== 2/4 替换 dist（保留 profiles） ==='
Get-CimInstance Win32_Process | Where-Object { $_.Name -eq 'CourseHub.exe' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
Start-Sleep -Seconds 2
Remove-Item (Join-Path $dist 'app') -Recurse -Force -ErrorAction SilentlyContinue
Remove-Item (Join-Path $dist 'runtime') -Recurse -Force -ErrorAction SilentlyContinue
Remove-Item (Join-Path $dist 'CourseHub.exe') -Force -ErrorAction SilentlyContinue
Copy-Item (Join-Path $appimg '刷课中枢.exe') (Join-Path $dist 'CourseHub.exe') -Force
Copy-Item (Join-Path $appimg 'app') (Join-Path $dist 'app') -Recurse -Force
Copy-Item (Join-Path $appimg 'runtime') (Join-Path $dist 'runtime') -Recurse -Force

# 关键：jpackage 按 exe 名找同名 .cfg。启动器改名 CourseHub.exe 后必须补 CourseHub.cfg
Copy-Item (Join-Path $dist 'app\刷课中枢.cfg') (Join-Path $dist 'app\CourseHub.cfg') -Force

Write-Host '=== 3/4 安装包放项目根 ==='
$inst = Join-Path $desk 'build\compose\binaries\main\exe\刷课中枢-0.12.0.exe'
Copy-Item $inst (Join-Path $proj '刷课中枢.exe') -Force

Write-Host '=== 4/4 完成 ==='
Write-Host "dist 启动器: $(Join-Path $dist 'CourseHub.exe')"
Write-Host "安装包:      $(Join-Path $proj '刷课中枢.exe')"
Write-Host "登录态保留:  $(Test-Path (Join-Path $dist 'profiles\default\state\cookies.json'))"
