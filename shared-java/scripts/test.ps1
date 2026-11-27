param(
  [Parameter(Mandatory=$true)][string]$JdkHome,
  [Parameter(Mandatory=$true)][string]$JsonJar,
  [string]$EvidenceRoot=''
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$jdk=(Resolve-Path -LiteralPath $JdkHome).Path
$json=(Resolve-Path -LiteralPath $JsonJar).Path
$javac=Join-Path $jdk 'bin\javac.exe'
$java=Join-Path $jdk 'bin\java.exe'
foreach($p in @($javac,$java,$json)){if(-not(Test-Path -LiteralPath $p)){throw "Missing test input: $p"}}
if(-not $EvidenceRoot){$EvidenceRoot=Join-Path $root ('dist\test\'+(Get-Date -Format 'yyyyMMdd-HHmmss'))}
$evidence=[IO.Path]::GetFullPath($EvidenceRoot)
if(Test-Path -LiteralPath $evidence){throw "EvidenceRoot already exists; choose a new path: $evidence"}
$classes=Join-Path $evidence 'classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$sources=@(
  (Join-Path $root 'dev\owornate\shared\PublicHideState.java'),
  (Join-Path $root 'tests\PublicHideStateTest.java')
)
& $javac -encoding UTF-8 -source 8 -target 8 -cp $json -d $classes @sources
if($LASTEXITCODE -ne 0){throw 'test javac failed'}
$log=Join-Path $evidence 'PublicHideStateTest.log'
& $java -cp "$classes;$json" PublicHideStateTest 2>&1 | Tee-Object -FilePath $log
if($LASTEXITCODE -ne 0){throw "PublicHideStateTest failed; see $log"}
"shared-java tests passed; evidence=$evidence"
