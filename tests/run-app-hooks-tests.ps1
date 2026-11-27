#requires -Version 5.1
# AppHooks ordering test with the real dev.owornate.hide package. No device access.
param(
    [Parameter(Mandatory=$true)][string]$JdkHome,
    [Parameter(Mandatory=$true)][string]$JsonJar,
    [Parameter(Mandatory=$true)][string]$BuildRoot
)
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$BuildRoot = [IO.Path]::GetFullPath($BuildRoot)
$classes = Join-Path $BuildRoot 'classes'
$runtime = Join-Path $BuildRoot 'runtime'
if (Test-Path -LiteralPath $runtime) { Remove-Item -LiteralPath $runtime -Recurse -Force }
New-Item -ItemType Directory -Force -Path $classes, $runtime | Out-Null
$javac = Join-Path $JdkHome 'bin/javac.exe'
$java = Join-Path $JdkHome 'bin/java.exe'

$package = Join-Path $BuildRoot ('hide-' + [Guid]::NewGuid().ToString('N') + '.owo')
& (Join-Path $project 'plugins/pack-plugin.ps1') -PluginDirectory (Join-Path $project 'plugins/hide') -OutputFile $package | Out-Null

$sources = @('PluginManifest', 'PluginRepository', 'PluginRunner', 'AppHooks', 'RuntimeErrors') |
    ForEach-Object { Join-Path $project ('src/dev/codex/watchworkshop/' + $_ + '.java') }
$sources += @(
    (Join-Path $PSScriptRoot 'launcher-stubs/android/content/Context.java'),
    (Join-Path $PSScriptRoot 'state-stubs/android/content/SharedPreferences.java'),
    (Join-Path $PSScriptRoot 'launcher-stubs/dev/codex/watchworkshop/AdbClient.java'),
    (Join-Path $PSScriptRoot 'upgrade-stubs/dev/codex/watchworkshop/ModuleManager.java'),
    (Join-Path $PSScriptRoot 'AppHooksTest.java'))
& $javac '-J-Duser.language=en' -encoding UTF-8 --release 8 -Xlint:-options -cp $JsonJar -d $classes @sources 2>&1 |
    Tee-Object -FilePath (Join-Path $BuildRoot 'compile.log')
if ($LASTEXITCODE -ne 0) { throw 'AppHooksTest compile failed' }
$classPath = $classes + [IO.Path]::PathSeparator + $JsonJar
& $java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp $classPath `
    dev.codex.watchworkshop.AppHooksTest $runtime $package 2>&1 | Tee-Object -FilePath (Join-Path $BuildRoot 'test.log')
if ($LASTEXITCODE -ne 0) { throw 'AppHooksTest failed' }
