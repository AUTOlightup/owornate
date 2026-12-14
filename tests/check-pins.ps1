#requires -Version 5.1
<#
.SYNOPSIS
    Fast static checks for OWOrnate SHA-256 pins, asset mirrors, dead-asset removal,
    Frida 16 hook ordering, hide plugin isolation, and UTF-8 LF encoding rules.
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$checks = 0

function Assert-Check([bool]$ok, [string]$message) {
    if (-not $ok) { throw "check-pins FAILED: $message" }
    $script:checks++
}

function Get-Sha256([string]$path) {
    return (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
}

# 1) Frozen standalone runtime pins in runtime-manage.sh, widget-manage.sh, and assets/monet/
$runtimeControl = [IO.File]::ReadAllText((Join-Path $project 'standalone/runtime-manage.sh'))
$widgetControl = [IO.File]::ReadAllText((Join-Path $project 'widget-host/widget-manage.sh'))

$standalonePins = @(
    @{ Name = 'runtime-core.js'; Key = 'CORE_SHA'; InWidget = $true },
    @{ Name = 'runtime-commit.js'; Key = 'COMMIT_SHA'; InWidget = $true },
    @{ Name = 'runtime-service.sh'; Key = 'SERVICE_SHA'; InWidget = $false },
    @{ Name = 'settings-core.js'; Key = 'SETTINGS_CORE_SHA'; InWidget = $true },
    @{ Name = 'settings-commit.js'; Key = 'SETTINGS_COMMIT_SHA'; InWidget = $true },
    @{ Name = 'systemui-core.js'; Key = 'SYSTEMUI_CORE_SHA'; InWidget = $true },
    @{ Name = 'systemui-commit.js'; Key = 'SYSTEMUI_COMMIT_SHA'; InWidget = $true }
)
foreach ($pin in $standalonePins) {
    $src = Join-Path $project ('standalone/' + $pin.Name)
    $dst = Join-Path $project ('assets/monet/' + $pin.Name)
    $sha = Get-Sha256 $src
    Assert-Check ($runtimeControl -match ('(?m)^' + $pin.Key + '=' + $sha + '\r?$')) "runtime-manage.sh pin $($pin.Key)"
    if ($pin.InWidget) {
        Assert-Check ($widgetControl -match ('(?m)^' + $pin.Key + '=' + $sha + '\r?$')) "widget-manage.sh pin $($pin.Key)"
    }
    Assert-Check ((Get-Sha256 $dst) -eq $sha) "assets/monet/$($pin.Name) mirrors standalone/$($pin.Name)"
}

# 2) Widget-host, capture, and plugin-page asset mirrors + build-v14.ps1 -Check
& (Join-Path $project 'widget-host/build-v14.ps1') -Check | Out-Null
$script:checks++

foreach ($pair in @(
    @{ Src = 'widget-host/WatchHide-Launcher-Hook-v13.js'; Dst = 'assets/widget-host/WatchHide-Launcher-Hook-v13.js' },
    @{ Src = 'widget-host/WatchHide-Launcher-Hook-v14.js'; Dst = 'assets/widget-host/WatchHide-Launcher-Hook-v14.js' },
    @{ Src = 'widget-host/widget-manage.sh'; Dst = 'assets/widget-host/widget-manage.sh' },
    @{ Src = 'standalone/module-manage.sh'; Dst = 'assets/monet/module-manage.sh' },
    @{ Src = 'standalone/runtime-manage.sh'; Dst = 'assets/monet/runtime-manage.sh' },
    @{ Src = 'capture/capture.sh'; Dst = 'assets/capture/capture.sh' },
    @{ Src = 'plugin-page/bridge.js'; Dst = 'assets/plugin-page/bridge.js' },
    @{ Src = 'plugin-page/base.css'; Dst = 'assets/plugin-page/base.css' }
)) {
    $sSha = Get-Sha256 (Join-Path $project $pair.Src)
    $dSha = Get-Sha256 (Join-Path $project $pair.Dst)
    Assert-Check ($sSha -eq $dSha) "$($pair.Dst) mirrors $($pair.Src)"
}

# 3) Dead assets must stay absent
foreach ($dead in @(
    'assets/widget-host/WatchHide-Launcher-Hook-v11.js',
    'assets/widget-host/WatchHide-Launcher-Hook-v12.js',
    'assets/monet/hook.js',
    'assets/monet/monet-service.sh',
    'assets/monet/runtime-hook.js',
    'assets/monet/theme.jar'
)) {
    Assert-Check (-not (Test-Path -LiteralPath (Join-Path $project $dead))) "dead asset absent: $dead"
}

# 4) Editable plugin hooks: Java.choose before .implementation =, no broken Frida 16 chain()
foreach ($hookRel in @(
    'plugins/launcher/monet/hook.js',
    'plugins/launcher/widgets/hook.js',
    'plugins/hide/hooks/settings.js'
)) {
    $text = [IO.File]::ReadAllText((Join-Path $project $hookRel), [Text.Encoding]::UTF8)
    $chooseIdx = $text.LastIndexOf('Java.choose(')
    $implIdx = $text.IndexOf('.implementation =')
    Assert-Check ($chooseIdx -ge 0 -and $implIdx -gt $chooseIdx) "$hookRel places Java.choose before .implementation ="
    Assert-Check (-not $text.Contains("typeof previous === 'function'")) "$hookRel does not use broken Frida 16 chain()"
}

# 5) Public plugins and manager sources remain generic (no QQ/Tencent/PowerGuard references)
foreach ($rel in @('plugins/hide', 'plugins/storage-threshold', 'plugins/hotspot', 'src', 'tools')) {
    $scanFiles = Get-ChildItem -LiteralPath (Join-Path $project $rel) -Recurse -File
    foreach ($file in $scanFiles) {
        $content = [IO.File]::ReadAllText($file.FullName, [Text.Encoding]::UTF8)
        Assert-Check ($content -notmatch '(?i)tencent|wearqq|powerguard|bluepoint|blue-point|qq-hook') "generic public isolation: $($file.FullName)"
    }
}

# 6) Editable .sh and .js files under source/ (excluding dist/work/build, fixtures, and frozen v11-v14) must be UTF-8 no-BOM LF
$scriptFiles = Get-ChildItem -LiteralPath $project -Recurse -File | Where-Object {
    $_.Extension -in '.sh', '.js' -and
    $_.FullName -notmatch '[\\/](dist|work|build|fixtures)[\\/]' -and
    $_.Name -notmatch '^WatchHide-Launcher-Hook-v\d+\.js$'
}
foreach ($file in $scriptFiles) {
    $bytes = [IO.File]::ReadAllBytes($file.FullName)
    $hasBom = $bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF
    Assert-Check (-not $hasBom) "no UTF-8 BOM: $($file.FullName)"
    $hasCr = [Array]::IndexOf($bytes, [byte]13) -ge 0
    Assert-Check (-not $hasCr) "LF only (no CR): $($file.FullName)"
}

Write-Output "check-pins: OK ($checks checks)"
