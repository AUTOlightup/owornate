param(
  [Parameter(Mandatory=$true)][string]$JdkHome,
  [Parameter(Mandatory=$true)][string]$SdkRoot,
  [string]$Platform='android-35',
  [string]$BuildTools='35.0.0',
  [string]$OutputDir=''
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$jdk=(Resolve-Path -LiteralPath $JdkHome).Path
$sdk=(Resolve-Path -LiteralPath $SdkRoot).Path
$android=Join-Path $sdk "platforms\$Platform\android.jar"
$d8=Join-Path $sdk "build-tools\$BuildTools\d8.bat"
foreach($p in @((Join-Path $jdk 'bin\javac.exe'),(Join-Path $jdk 'bin\jar.exe'),$android,$d8)){if(-not(Test-Path -LiteralPath $p)){throw "Missing toolchain input: $p"}}
if(-not $OutputDir){$OutputDir=Join-Path $root 'dist\powerguard'}
$out=[IO.Path]::GetFullPath($OutputDir)
$distPrefix=[IO.Path]::GetFullPath((Join-Path $root 'dist'))+[IO.Path]::DirectorySeparatorChar
if(-not ($out+[IO.Path]::DirectorySeparatorChar).StartsWith($distPrefix,[StringComparison]::OrdinalIgnoreCase)){throw "OutputDir must stay under $root\dist"}
function Get-SafeChild([string]$child,[string]$parent){$c=[IO.Path]::GetFullPath($child);$p=[IO.Path]::GetFullPath($parent).TrimEnd([IO.Path]::DirectorySeparatorChar)+[IO.Path]::DirectorySeparatorChar;if(-not $c.StartsWith($p,[StringComparison]::OrdinalIgnoreCase)){throw "Unsafe recursive target: $c"};return $c}
foreach($part in @('classes','dex')){ $target=Get-SafeChild (Join-Path $out $part) $out; if(Test-Path -LiteralPath $target){Remove-Item -LiteralPath $target -Recurse -Force} }
New-Item -ItemType Directory -Force -Path (Join-Path $out 'classes'),(Join-Path $out 'dex') | Out-Null
$sources=@(
  (Join-Path $root 'shared-java\dev\owornate\shared\PublicHideState.java'),
  (Join-Path $root 'powerguard\src\PowerGuard.java'),
  (Join-Path $root 'powerguard\src\GuardPolicy.java'),
  (Join-Path $root 'powerguard\src\SleepState.java')
)
$env:JAVA_HOME=$jdk
& (Join-Path $jdk 'bin\javac.exe') -encoding UTF-8 -source 8 -target 8 -cp $android -d (Join-Path $out 'classes') @sources
if($LASTEXITCODE -ne 0){throw 'javac failed'}
& (Join-Path $jdk 'bin\jar.exe') --create --file (Join-Path $out 'classes.jar') --date=1980-01-01T00:00:02Z --no-manifest -C (Join-Path $out 'classes') .
if($LASTEXITCODE -ne 0){throw 'jar failed'}
& $d8 --min-api 27 --lib $android --output (Join-Path $out 'dex') (Join-Path $out 'classes.jar')
if($LASTEXITCODE -ne 0){throw 'd8 failed'}
& (Join-Path $jdk 'bin\jar.exe') --create --file (Join-Path $out 'guard.jar') --date=1980-01-01T00:00:02Z --no-manifest -C (Join-Path $out 'dex') classes.dex
if($LASTEXITCODE -ne 0){throw 'dex jar failed'}
$hash=(Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $out 'guard.jar')).Hash
Set-Content -LiteralPath (Join-Path $out 'guard.jar.sha256') -Value "$hash  guard.jar" -Encoding ASCII
foreach($part in @('classes','dex','classes.jar')){$target=Get-SafeChild (Join-Path $out $part) $out;if(Test-Path -LiteralPath $target){Remove-Item -LiteralPath $target -Recurse -Force}}
[PSCustomObject]@{Artifact=(Join-Path $out 'guard.jar');Size=(Get-Item -LiteralPath (Join-Path $out 'guard.jar')).Length;Sha256=$hash} | ConvertTo-Json -Compress
