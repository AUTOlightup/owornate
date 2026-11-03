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
New-Item -ItemType Directory -Force -Path $evidence | Out-Null
$classes=Join-Path $evidence 'classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$sources=@(
  (Join-Path $root 'shared-java\dev\owornate\shared\PublicHideState.java'),
  (Join-Path $root 'powerguard\src\GuardPolicy.java'),
  (Join-Path $root 'powerguard\src\SleepState.java'),
  (Join-Path $root 'powerguard\tests\GuardPolicyTest.java'),
  (Join-Path $root 'powerguard\tests\SleepStateTest.java'),
  (Join-Path $root 'powerguard\tests\PublicHideStateTest.java'),
  (Join-Path $root 'powerguard\tests\PowerGuardCallerTest.java')
)
& $javac -encoding UTF-8 -source 8 -target 8 -cp $json -d $classes @sources
if($LASTEXITCODE -ne 0){throw 'test javac failed'}
$tests=@('PublicHideStateTest','GuardPolicyTest','SleepStateTest')
foreach($name in $tests){
  $log=Join-Path $evidence ($name+'.log')
  & $java -cp "$classes;$json" $name 2>&1 | Tee-Object -FilePath $log
  if($LASTEXITCODE -ne 0){throw "$name failed; see $log"}
}
$callerLog=Join-Path $evidence 'PowerGuardCallerTest.log'
& $java -cp "$classes;$json" PowerGuardCallerTest (Join-Path $root 'powerguard\src\PowerGuard.java') 2>&1 | Tee-Object -FilePath $callerLog
if($LASTEXITCODE -ne 0){throw "PowerGuardCallerTest failed; see $callerLog"}
$hook=Join-Path $root 'systemui\qq-hook.js'
& node --check $hook
if($LASTEXITCODE -ne 0){throw 'qq-hook.js syntax failed'}
$nodeLog=Join-Path $evidence 'qq-hook.test.log'
& node (Join-Path $root 'tests\qq-hook.test.js') 2>&1 | Tee-Object -FilePath $nodeLog
if($LASTEXITCODE -ne 0){throw "qq-hook fixture failed; see $nodeLog"}
$resolvedClasses=[IO.Path]::GetFullPath($classes)
$evidencePrefix=[IO.Path]::GetFullPath($evidence).TrimEnd('\')+[IO.Path]::DirectorySeparatorChar
if(-not $resolvedClasses.StartsWith($evidencePrefix,[StringComparison]::OrdinalIgnoreCase)){throw "Unsafe class cleanup: $resolvedClasses"}
Remove-Item -LiteralPath $resolvedClasses -Recurse -Force
"shared-qq tests passed; evidence=$evidence"
