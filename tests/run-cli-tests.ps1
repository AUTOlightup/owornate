[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$JdkHome,
    [Parameter(Mandatory=$true)][string]$JsonJar,
    [Parameter(Mandatory=$true)][string]$Python,
    [Parameter(Mandatory=$true)][string]$PackageFile,
    [Parameter(Mandatory=$true)][string]$BuildRoot
)

$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent $PSScriptRoot
$JdkHome = [IO.Path]::GetFullPath($JdkHome)
$JsonJar = [IO.Path]::GetFullPath($JsonJar)
$Python = [IO.Path]::GetFullPath($Python)
$PackageFile = [IO.Path]::GetFullPath($PackageFile)
$BuildRoot = [IO.Path]::GetFullPath($BuildRoot)
$javac = Join-Path $JdkHome 'bin/javac.exe'
$java = Join-Path $JdkHome 'bin/java.exe'

foreach ($req in @($javac, $java, $JsonJar, $Python, $PackageFile)) {
    if (!(Test-Path -LiteralPath $req -PathType Leaf)) {
        throw "缺少 CLI 测试依赖: $req"
    }
}

$runRoot = Join-Path $BuildRoot ('run-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
$classes = Join-Path $runRoot 'classes'
$runtime = Join-Path $runRoot 'runtime'
New-Item -ItemType Directory -Path $classes, $runtime -Force | Out-Null

$sources = @(
    (Join-Path $projectRoot 'src/dev/codex/watchworkshop/PluginManifest.java'),
    (Join-Path $projectRoot 'src/dev/codex/watchworkshop/PluginRepository.java'),
    (Join-Path $projectRoot 'src/dev/codex/watchworkshop/ThemeConfig.java'),
    (Join-Path $projectRoot 'src/dev/codex/watchworkshop/ModuleState.java'),
    (Join-Path $projectRoot 'src/dev/codex/watchworkshop/CliDispatcher.java'),
    (Join-Path $PSScriptRoot 'CliDispatcherTest.java')
)
foreach ($source in $sources) {
    if (!(Test-Path -LiteralPath $source -PathType Leaf)) {
        throw "缺少 CLI 测试源码: $source"
    }
}

$utf8 = New-Object System.Text.UTF8Encoding($false)
[Console]::OutputEncoding = $utf8
$OutputEncoding = $utf8

& $javac -encoding UTF-8 --release 8 -Xlint:-options -cp $JsonJar -d $classes @sources
if ($LASTEXITCODE -ne 0) { throw 'CliDispatcherTest 编译失败' }

$cp = $classes + [IO.Path]::PathSeparator + $JsonJar
& $java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' `
    "-Dcli.test.root=$runtime" `
    "-Dcli.monet.package=$PackageFile" `
    -cp $cp dev.codex.watchworkshop.CliDispatcherTest
if ($LASTEXITCODE -ne 0) { throw 'CliDispatcherTest 运行失败' }

& $Python (Join-Path $PSScriptRoot 'cli_ctl_unit.py')
if ($LASTEXITCODE -ne 0) { throw 'cli_ctl_unit.py 运行失败' }

Write-Host "CLI tests: OK ($runRoot)"
