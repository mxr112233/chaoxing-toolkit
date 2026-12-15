[CmdletBinding()]
param(
    [string]$StageDir,
    [string]$OutDir,
    [string]$WixBin = 'D:\WiX-Toolset-3.14\tools',
    [string]$Version = '1.0.2'
)

$ErrorActionPreference = 'Stop'
$Repo = Split-Path -Parent $PSScriptRoot
if (-not $StageDir) { $StageDir = Join-Path $Repo '.tmp\package-stage' }
if (-not $OutDir) { $OutDir = Join-Path $Repo 'dist' }
$MsiSrc = Join-Path $Repo 'installer\msi'
$LauncherSrc = Join-Path $Repo 'installer\launcher\SuperStar.cs'
$LauncherIcon = Join-Path $Repo 'installer\launcher\SuperStar.ico'
$BuildDir = Join-Path $env:TEMP 'superstar-msi-build'
$Csc = 'C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe'

foreach ($tool in @('heat.exe', 'candle.exe', 'light.exe')) {
    if (-not (Test-Path (Join-Path $WixBin $tool))) { throw ('缺少 WiX 工具：' + (Join-Path $WixBin $tool)) }
}
foreach ($file in @($LauncherSrc, $LauncherIcon)) {
    if (-not (Test-Path $file)) { throw ('缺少启动器源文件：' + $file) }
}
foreach ($required in @('app.jar', 'python.exe', 'runtime\bin\java.exe', 'service\worker.py', 'upstream')) {
    if (-not (Test-Path (Join-Path $StageDir $required))) { throw ('打包镜像不完整，缺少：' + $required) }
}

if (Test-Path $BuildDir) { Remove-Item $BuildDir -Recurse -Force }
New-Item -ItemType Directory -Path $BuildDir -Force | Out-Null

Write-Host '[1/5] 编译启动器'
$launcher = Join-Path $BuildDir 'SuperStar.exe'
& $Csc /nologo /target:winexe /platform:x64 /optimize+ /win32icon:$LauncherIcon /out:$launcher /reference:System.Windows.Forms.dll /reference:System.Drawing.dll $LauncherSrc
if ($LASTEXITCODE -ne 0) { throw '启动器编译失败' }

Write-Host '[2/5] 组装安装目录（根目录只放 SuperStar.exe，其余全部放进 app\）'
$LayoutDir = Join-Path $BuildDir 'layout'
$AppLayout = Join-Path $LayoutDir 'app'
New-Item -ItemType Directory -Path $AppLayout -Force | Out-Null
Copy-Item -LiteralPath $launcher -Destination (Join-Path $LayoutDir 'SuperStar.exe')
foreach ($item in Get-ChildItem -LiteralPath $StageDir -Force) {
    if ($item.Name -ieq 'SuperStar.exe') { continue }
    Copy-Item -LiteralPath $item.FullName -Destination (Join-Path $AppLayout $item.Name) -Recurse -Force
}
$rootNames = @(Get-ChildItem -LiteralPath $LayoutDir -Force | ForEach-Object { $_.Name })
if ($rootNames.Count -ne 2 -or $rootNames -notcontains 'SuperStar.exe' -or $rootNames -notcontains 'app') {
    throw ('安装根目录布局不符合预期：' + ($rootNames -join ', '))
}

Write-Host '[3/5] 生成文件清单（heat）'
& (Join-Path $WixBin 'heat.exe') dir $LayoutDir -cg Payload -dr INSTALLDIR -gg -g1 -sfrag -srd -sreg -var var.SourceDir -out (Join-Path $BuildDir 'payload.wxs')
if ($LASTEXITCODE -ne 0) { throw 'heat 失败' }

Copy-Item (Join-Path $MsiSrc 'main.wxs') $BuildDir -Force
Copy-Item (Join-Path $MsiSrc 'license.rtf') $BuildDir -Force
Copy-Item (Join-Path $MsiSrc 'WixUI_zh_cn.wxl') $BuildDir -Force

Write-Host '[4/5] 编译 WiX 定义（candle）'
Push-Location $BuildDir
try {
    & (Join-Path $WixBin 'candle.exe') ('-dSourceDir=' + $LayoutDir) ('-dLicenseRtf=' + (Join-Path $MsiSrc 'license.rtf')) 'main.wxs' 'payload.wxs' -ext WixUIExtension -out ($BuildDir + '\')
    if ($LASTEXITCODE -ne 0) { throw 'candle 失败' }

    Write-Host '[5/5] 链接安装包（light，大包需要几分钟）'
    New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
    $msi = Join-Path $OutDir ('SuperStar-Setup-' + $Version + '.msi')
    & (Join-Path $WixBin 'light.exe') -ext WixUIExtension -sval -cultures:en-us -loc (Join-Path $BuildDir 'WixUI_zh_cn.wxl') -pdbout (Join-Path $BuildDir 'SuperStar.wixpdb') -out $msi (Join-Path $BuildDir 'main.wixobj') (Join-Path $BuildDir 'payload.wixobj')
    if ($LASTEXITCODE -ne 0) { throw 'light 失败' }
} finally {
    Pop-Location
}

$sizeMB = [math]::Round((Get-Item $msi).Length / 1MB, 1)
Write-Host ('完成：' + $msi + '（' + $sizeMB + ' MB）')
[pscustomobject]@{ Msi = $msi; SizeMB = $sizeMB; LauncherBytes = (Get-Item $launcher).Length }
