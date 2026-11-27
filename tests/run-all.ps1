#requires -Version 5.1
<#
.SYNOPSIS
    Serial offline test runner for OWOrnate (no ADB, no network, no watch mutation).
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$JdkHome,
    [Parameter(Mandatory = $true)][string]$SdkRoot,
    [Parameter(Mandatory = $true)][string]$JsonJar,
    [Parameter(Mandatory = $true)][string]$Python,
    [Parameter(Mandatory = $true)][string]$Bash,
    [Parameter(Mandatory = $true)][string]$BuildRoot
)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$JdkHome = (Resolve-Path -LiteralPath $JdkHome).Path
$SdkRoot = (Resolve-Path -LiteralPath $SdkRoot).Path
$JsonJar = (Resolve-Path -LiteralPath $JsonJar).Path
$Python = (Resolve-Path -LiteralPath $Python).Path
$Bash = (Resolve-Path -LiteralPath $Bash).Path
$BuildRoot = [IO.Path]::GetFullPath($BuildRoot)
$androidJar = Join-Path $SdkRoot 'platforms\android-35\android.jar'

foreach ($req in @((Join-Path $JdkHome 'bin\javac.exe'), $androidJar, $JsonJar, $Python, $Bash)) {
    if (-not (Test-Path -LiteralPath $req -PathType Leaf)) { throw "Missing dependency: $req" }
}

$env:JAVA_HOME = $JdkHome
$env:PATH = (Split-Path -Parent $Bash) + ';' + (Join-Path $JdkHome 'bin') + ';' + $env:PATH
New-Item -ItemType Directory -Force -Path $BuildRoot | Out-Null

$results = New-Object System.Collections.Generic.List[object]

function Invoke-Suite([string]$name, [scriptblock]$action) {
    Write-Host "=== [$name] ==="
    $sw = [Diagnostics.Stopwatch]::StartNew()
    & $action
    if ($LASTEXITCODE -ne $null -and $LASTEXITCODE -ne 0) {
        throw "Suite failed ($name): exit code $LASTEXITCODE"
    }
    $sw.Stop()
    $results.Add([PSCustomObject]@{ Suite = $name; Seconds = [math]::Round($sw.Elapsed.TotalSeconds, 2) })
}

# 1) Static pin / mirror / encoding / Frida-16 safety checks
Invoke-Suite 'check-pins' {
    & (Join-Path $PSScriptRoot 'check-pins.ps1')
}

# 2) Node JS syntax checks & unit suites
Invoke-Suite 'node-syntax' {
    $hooks = @(
        'plugins/launcher/monet/hook.js',
        'plugins/launcher/widgets/hook.js',
        'plugins/launcher/capture/hook.js',
        'plugins/hide/hooks/launcher.js',
        'plugins/hide/hooks/settings.js',
        'plugins/hide/hooks/systemui.js',
        'shared-qq/systemui/qq-hook.js'
    )
    foreach ($rel in $hooks) {
        & node --check (Join-Path $project $rel)
        if ($LASTEXITCODE -ne 0) { throw "node --check failed: $rel" }
    }
}

Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*_test.js' | Sort-Object Name | ForEach-Object {
    $file = $_.FullName
    Invoke-Suite $_.Name {
        & node $file
        if ($LASTEXITCODE -ne 0) { throw "Node test failed: $($file)" }
    }
}

# 3) Pack example packages needed by Python controller suites, then run all *_test.py
$examplePkgDir = Join-Path $BuildRoot 'example-packages'
New-Item -ItemType Directory -Force -Path $examplePkgDir | Out-Null
$alipayGlobalPkg = Join-Path $examplePkgDir 'alipay-global.owo'
$alipayTapPkg = Join-Path $examplePkgDir 'alipay-tap.owo'
Invoke-Suite 'pack-example-plugins' {
    if (Test-Path -LiteralPath $alipayGlobalPkg) { Remove-Item -LiteralPath $alipayGlobalPkg -Force }
    if (Test-Path -LiteralPath $alipayTapPkg) { Remove-Item -LiteralPath $alipayTapPkg -Force }
    & (Join-Path $project 'plugins/alipay-global/build.ps1') -OutputFile $alipayGlobalPkg | Out-Null
    & (Join-Path $project 'plugins/alipay-tap/build.ps1') -OutputFile $alipayTapPkg | Out-Null
}

$pyCwd = Join-Path $BuildRoot 'py-cwd'
New-Item -ItemType Directory -Force -Path $pyCwd | Out-Null
Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*_test.py' | Sort-Object Name | ForEach-Object {
    $file = $_.FullName
    $name = $_.Name
    $raw = [IO.File]::ReadAllText($file, [Text.Encoding]::UTF8)
    $hasBash = ($raw -match '--bash')
    $pkg = if ($name -eq 'alipay_global_controller_test.py') { $alipayGlobalPkg }
           elseif ($name -eq 'alipay_tap_controller_test.py') { $alipayTapPkg }
           else { '' }
    Invoke-Suite $name {
        Push-Location $pyCwd
        try {
            $pyArgs = @($file)
            if ($pkg) { $pyArgs += @('--package', $pkg) }
            if ($hasBash) { $pyArgs += @('--bash', $Bash) }
            & $Python @pyArgs
            if ($LASTEXITCODE -ne 0) { throw "Python test failed: $($file)" }
        } finally {
            Pop-Location
        }
    }
}

# 4) Pack launcher .owo fixtures into BuildRoot for launcher/monet-settings suites
$launcherPkgDir = Join-Path $BuildRoot 'launcher-packages'
Invoke-Suite 'pack-launcher-plugins' {
    & (Join-Path $project 'plugins/pack-launcher-plugins.ps1') -OutputDir $launcherPkgDir | Out-Null
    & (Join-Path $project 'plugins/pack-plugin.ps1') -PluginDirectory (Join-Path $project 'plugins/examples/launcher-keep-awake') -OutputFile (Join-Path $launcherPkgDir 'launcher-keep-awake-1.0.1.owo') | Out-Null
}
$monetPkg = (Get-ChildItem -LiteralPath $launcherPkgDir -Filter 'monet-*.owo' -File | Select-Object -First 1).FullName
if (-not $monetPkg) { throw "Missing monet-*.owo in $launcherPkgDir" }
$stateTestWork = Join-Path $project ('work\state-test-' + [Guid]::NewGuid().ToString('N'))

# 5) PowerShell Java test suites
$psSuites = @(
    @{ Name = 'run-adb-client-decode-test.ps1'; Args = @{ JdkHome = $JdkHome; BuildRoot = (Join-Path $BuildRoot 'adb-decode') } },
    @{ Name = 'run-anniversary-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; BuildRoot = (Join-Path $BuildRoot 'anniversary') } },
    @{ Name = 'run-app-hooks-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; BuildRoot = (Join-Path $BuildRoot 'app-hooks') } },
    @{ Name = 'run-countdown-tests.ps1'; Args = @{ JdkHome = $JdkHome; BuildRoot = (Join-Path $BuildRoot 'countdown') } },
    @{ Name = 'run-launcher-plugin-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; PackageDir = $launcherPkgDir; BuildRoot = (Join-Path $BuildRoot 'launcher-plugin') } },
    @{ Name = 'run-launcher-plugin-tools-tests.ps1'; Args = @{ BuildRoot = (Join-Path $BuildRoot 'launcher-plugin-tools') } },
    @{ Name = 'run-management-tests.ps1'; Args = @{ JdkHome = $JdkHome; BuildRoot = (Join-Path $BuildRoot 'management') } },
    @{ Name = 'run-monet-settings-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; PackageFile = $monetPkg; BuildRoot = (Join-Path $BuildRoot 'monet-settings') } },
    @{ Name = 'run-owornate-tests.ps1'; Args = @{ JdkHome = $JdkHome; BuildRoot = (Join-Path $BuildRoot 'owornate') } },
    @{ Name = 'run-plugin-development-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; Bash = $Bash; BuildRoot = (Join-Path $BuildRoot 'plugin-dev') } },
    @{ Name = 'run-plugin-pages-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; Bash = $BASH; BuildRoot = (Join-Path $BuildRoot 'plugin-pages') } },
    @{ Name = 'run-plugin-repository-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; BuildRoot = (Join-Path $BuildRoot 'plugin-repo') } },
    @{ Name = 'run-plugin-restore-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; BuildRoot = (Join-Path $BuildRoot 'plugin-restore') } },
    @{ Name = 'run-plugin-runner-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; Bash = $Bash; BuildRoot = (Join-Path $BuildRoot 'plugin-runner') } },
    @{ Name = 'run-plugin-upgrade-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; BuildRoot = (Join-Path $BuildRoot 'plugin-upgrade') } },
    @{ Name = 'run-state-tests.ps1'; Args = @{ ProjectRoot = $project; JdkHome = $JdkHome; JsonJar = $JsonJar; BuildRoot = $stateTestWork } },
    @{ Name = 'run-tests.ps1'; Args = @{ JdkHome = $JdkHome; BuildRoot = (Join-Path $BuildRoot 'palette-rsa') } },
    @{ Name = 'run-timetable-tests.ps1'; Args = @{ JdkHome = $JdkHome; AndroidJar = $androidJar; JsonJar = $JsonJar; BuildRoot = (Join-Path $BuildRoot 'timetable') } },
    @{ Name = 'run-update-client-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; BuildRoot = (Join-Path $BuildRoot 'update-client') } },
    @{ Name = 'run-widget-tests.ps1'; Args = @{ JdkHome = $JdkHome; BuildRoot = (Join-Path $BuildRoot 'widget') } },
    @{ Name = 'desktop_setup_test.ps1'; Args = @{} }
)

try {
    foreach ($suite in $psSuites) {
        $scriptPath = Join-Path $PSScriptRoot $suite.Name
        $scriptArgs = $suite.Args
        Invoke-Suite $suite.Name {
            $global:LASTEXITCODE = 0
            & $scriptPath @scriptArgs
        }
    }
} finally {
    if (Test-Path -LiteralPath $stateTestWork) { Remove-Item -LiteralPath $stateTestWork -Recurse -Force -ErrorAction SilentlyContinue }
    $workDir = Join-Path $project 'work'
    if ((Test-Path -LiteralPath $workDir) -and (@(Get-ChildItem -LiteralPath $workDir -Force).Count -eq 0)) {
        Remove-Item -LiteralPath $workDir -Force -ErrorAction SilentlyContinue
    }
}

# 6) shared-qq consumer tests
Invoke-Suite 'shared-qq/scripts/test.ps1' {
    $global:LASTEXITCODE = 0
    & (Join-Path $project 'shared-qq/scripts/test.ps1') -JdkHome $JdkHome -JsonJar $JsonJar -EvidenceRoot (Join-Path $BuildRoot 'shared-qq')
}

Write-Host ''
Write-Host '=== All Suites Summary ==='
$results | Format-Table -AutoSize | Out-String | Write-Host
Write-Host ("ALL SUITES PASSED: {0} suites" -f $results.Count)
