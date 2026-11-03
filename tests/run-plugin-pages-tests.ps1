#requires -Version 5.1
# app-v1 page protocol: parser, repository, routes, bridge messages, runner, and the real
# example control.sh under Git Bash with fake Android commands. No ADB or device access.
[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$JdkHome,
    [Parameter(Mandatory=$true)][string]$JsonJar,
    [Parameter(Mandatory=$true)][string]$Bash,
    [Parameter(Mandatory=$true)][string]$BuildRoot
)
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$BuildRoot = [IO.Path]::GetFullPath($BuildRoot)
$classes = Join-Path $BuildRoot 'classes'
$runtime = Join-Path $BuildRoot 'runtime'
$demoRuntime = Join-Path $BuildRoot 'demo-runtime'
New-Item -ItemType Directory -Force -Path $classes, $runtime, $demoRuntime | Out-Null
$javac = Join-Path $JdkHome 'bin/javac.exe'
$java = Join-Path $JdkHome 'bin/java.exe'
foreach ($file in @($javac, $java, $JsonJar, $Bash)) {
    if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing dependency: $file" }
}

# A fresh package so the demo test always exercises this source revision.
$sample = Join-Path $BuildRoot ('page-demo-' + [Guid]::NewGuid().ToString('N') + '.owo')
& (Join-Path $project 'plugins/pack-plugin.ps1') -PluginDirectory (Join-Path $project 'plugins/examples/page-demo') -OutputFile $sample | Out-Null

$sources = @('PluginManifest', 'PluginRepository', 'PluginRunner', 'PluginPageRoutes', 'PluginBridgeProtocol') |
    ForEach-Object { Join-Path $project ('src/dev/codex/watchworkshop/' + $_ + '.java') }
$sources += (Join-Path $PSScriptRoot 'PluginPagesTest.java')
$sources += (Join-Path $PSScriptRoot 'PluginPageDemoTest.java')
# Exercise the production error callbacks without constructing Android stub classes.
$activity = [IO.File]::ReadAllText((Join-Path $project 'src/dev/codex/watchworkshop/PluginPageActivity.java'))
$callbackStart = $activity.IndexOf('    private void reportPageProblem(')
$callbackEnd = $activity.IndexOf('        @Override public boolean onRenderProcessGone(', [Math]::Max(0, $callbackStart))
if ($callbackStart -lt 0 -or $callbackEnd -le $callbackStart) { throw 'Missing PluginPageActivity error callbacks' }
$callbacks = $activity.Substring($callbackStart, $callbackEnd - $callbackStart).Replace('android.graphics.Bitmap', 'Object') + "`n    }"
$failureTest = Join-Path $BuildRoot 'PluginPageFailureTest.java'
$template = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'PluginPageFailureTest.java.in'))
[IO.File]::WriteAllText($failureTest, $template.Replace('/* PRODUCTION_PAGE_FAILURE_CALLBACKS */', $callbacks), (New-Object Text.UTF8Encoding($false)))
$sources += $failureTest
& $javac '-J-Duser.language=en' -encoding UTF-8 --release 8 -Xlint:-options -cp $JsonJar -d $classes @sources 2>&1 |
    Tee-Object -FilePath (Join-Path $BuildRoot 'compile.log')
if ($LASTEXITCODE -ne 0) { throw 'PluginPagesTest compile failed' }

$classPath = $classes + [IO.Path]::PathSeparator + $JsonJar
& $java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' "-Dplugin.test.root=$runtime" `
    -cp $classPath dev.codex.watchworkshop.PluginPagesTest 2>&1 | Tee-Object -FilePath (Join-Path $BuildRoot 'pages-test.log')
if ($LASTEXITCODE -ne 0) { throw 'PluginPagesTest failed' }
& $java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' `
    -cp $classPath dev.codex.watchworkshop.PluginPageFailureTest (Join-Path $project 'plugins/hide/plugin.json') 2>&1 |
    Tee-Object -FilePath (Join-Path $BuildRoot 'failure-test.log')
if ($LASTEXITCODE -ne 0) { throw 'PluginPageFailureTest failed' }
& $java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' `
    -cp $classPath dev.codex.watchworkshop.PluginPageDemoTest $demoRuntime $sample $Bash 2>&1 |
    Tee-Object -FilePath (Join-Path $BuildRoot 'demo-test.log')
if ($LASTEXITCODE -ne 0) { throw 'PluginPageDemoTest failed' }
Write-Output "Sample package: $sample"
