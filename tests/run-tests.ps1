param([string]$JdkHome=$env:JAVA_HOME,[string]$BuildRoot='')
$ErrorActionPreference='Stop'
if(-not $JdkHome){$javac=Get-Command javac -ErrorAction SilentlyContinue;if($javac){$JdkHome=Split-Path (Split-Path $javac.Source -Parent) -Parent}}
if(-not $JdkHome -or !(Test-Path -LiteralPath "$JdkHome/bin/javac.exe")){throw '请通过-JdkHome或JAVA_HOME指定JDK。'}
$projectRoot=Split-Path -Parent $PSScriptRoot
$workBase=if([string]::IsNullOrWhiteSpace($BuildRoot)){Join-Path (Get-Location) 'work'}else{[IO.Path]::GetFullPath($BuildRoot)}

# ---------------------------------------------------------------------------
# 1) 调色板离线测试：app 侧预览类，纯 Java、不连设备。
# ---------------------------------------------------------------------------
$paletteSource=Join-Path $projectRoot 'src/dev/codex/watchworkshop/palette'
$testBuild=Join-Path $workBase ('watchworkshop-monet/palette-test-'+(Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
New-Item -ItemType Directory -Path $testBuild -Force | Out-Null
$testSources=@(Get-ChildItem -LiteralPath $paletteSource -Filter '*.java' -Recurse -File | Sort-Object FullName | ForEach-Object { $_.FullName })+@(Join-Path $PSScriptRoot 'ThemePalettePreviewTest.java')
& "$JdkHome/bin/javac.exe" -encoding UTF-8 --release 8 -Xlint:-options -d $testBuild @testSources
if($LASTEXITCODE -ne 0){throw 'test compile failed'}
& "$JdkHome/bin/java.exe" -cp $testBuild ThemePalettePreviewTest
if($LASTEXITCODE -ne 0){throw 'palette tests failed'}

# ---------------------------------------------------------------------------
# 2) RsaKeyStore 并发与稳定性测试：需要 src 里的 RsaKeyStore 一起编译。
#    16 个独立实例并发使用同一临时目录，断言只生成一份密钥对、private 与 public 匹配、
#    风暴之后新实例读取结果不变（不重新生成）。
# ---------------------------------------------------------------------------
$rsaBuild=Join-Path $workBase ('rsakeystore-build-'+(Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
New-Item -ItemType Directory -Path $rsaBuild -Force | Out-Null
$rsaSources=@(
    (Join-Path $projectRoot 'src/dev/codex/watchworkshop/RsaKeyStore.java'),
    (Join-Path $PSScriptRoot 'RsaKeyStoreTest.java')
)
& "$JdkHome/bin/javac.exe" -encoding UTF-8 --release 8 -Xlint:-options -d $rsaBuild @rsaSources
if($LASTEXITCODE -ne 0){throw 'rsa keystore test compile failed'}
& "$JdkHome/bin/java.exe" -cp $rsaBuild dev.codex.watchworkshop.RsaKeyStoreTest
if($LASTEXITCODE -ne 0){throw 'rsa keystore tests failed'}

# ---------------------------------------------------------------------------
# 3) WatchTheme 核心纯 Java 回归测试：CornerGeometry + ThemePalette，不连设备。
# ---------------------------------------------------------------------------
$helperVendor=Join-Path $projectRoot 'runtime-helper/vendor'
$helperNative=Join-Path $projectRoot 'runtime-helper/native-src/dev/codex/watchtheme'
$helperBuild=Join-Path $workBase ('watchtheme-helper-test-'+(Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
New-Item -ItemType Directory -Path $helperBuild -Force | Out-Null
$helperSources=@(Get-ChildItem -LiteralPath $helperVendor -Filter '*.java' -Recurse -File | Sort-Object FullName | ForEach-Object { $_.FullName })+@(
    (Join-Path $helperNative 'ThemePalette.java'),
    (Join-Path $helperNative 'CornerGeometry.java'),
    (Join-Path $PSScriptRoot 'WatchThemeHelperTest.java')
)
& "$JdkHome/bin/javac.exe" -encoding UTF-8 --release 17 -d $helperBuild @helperSources
if($LASTEXITCODE -ne 0){throw 'watchtheme helper test compile failed'}
& "$JdkHome/bin/java.exe" -cp $helperBuild WatchThemeHelperTest
if($LASTEXITCODE -ne 0){throw 'watchtheme helper tests failed'}
