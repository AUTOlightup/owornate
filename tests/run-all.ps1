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
    [Parameter(Mandatory = $true)][string]$BuildRoot,
    [switch]$Fast,
    [string]$RemoteLinux = ''
)

$ErrorActionPreference = 'Stop'
if ($RemoteLinux -and ($RemoteLinux -notmatch '^[A-Za-z0-9._@-]+$')) {
    throw "Invalid -RemoteLinux host alias: $RemoteLinux"
}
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

$totalSw = [Diagnostics.Stopwatch]::StartNew()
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
        'plugins/storage-threshold/hooks/systemui.js',
        'plugins/hotspot/hooks/launcher.js',
        'plugins/alipay-global/global-tap.js'
    )
    foreach ($rel in $hooks) {
        & node --check (Join-Path $project $rel)
        if ($LASTEXITCODE -ne 0) { throw "node --check failed: $rel" }
    }
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    $compositeSegments = @(
        'standalone/runtime-core.js',
        'plugins/launcher/monet/hook.js',
        'plugins/launcher/widgets/hook.js',
        'plugins/launcher/capture/hook.js',
        'standalone/runtime-commit.js'
    ) | ForEach-Object { [IO.File]::ReadAllText((Join-Path $project $_), $utf8NoBom) }
    $composite = ($compositeSegments -join "`n;`n") + "`n"
    $compositePath = Join-Path $BuildRoot 'composite-launcher-hook.js'
    $strictPath = Join-Path $BuildRoot 'composite-launcher-hook-strict.js'
    try {
        [IO.File]::WriteAllText($compositePath, $composite, $utf8NoBom)
        & node --check $compositePath
        if ($LASTEXITCODE -ne 0) { throw 'node --check failed: composite-launcher-hook.js' }

        [IO.File]::WriteAllText($strictPath, "{`n'use strict';`n" + $composite + "`n}`n", $utf8NoBom)
        & node --check $strictPath
        if ($LASTEXITCODE -ne 0) { throw 'node --check failed: composite-launcher-hook-strict.js' }
    } finally {
        if (Test-Path -LiteralPath $compositePath) { Remove-Item -LiteralPath $compositePath -Force }
        if (Test-Path -LiteralPath $strictPath) { Remove-Item -LiteralPath $strictPath -Force }
    }
}

$bashJsTests = @('hide_control_test.js', 'runtime_systemui_shared_test.js', 'runtime_v5_test.js', 'storage_threshold_test.js')
Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*_test.js' | Sort-Object Name | ForEach-Object {
    if (($Fast -or $RemoteLinux) -and ($bashJsTests -contains $_.Name)) { return }
    $file = $_.FullName
    Invoke-Suite $_.Name {
        & node $file
        if ($LASTEXITCODE -ne 0) { throw "Node test failed: $($file)" }
    }
}

# 3) Pack example packages needed by Python controller suites, then run Python/Bash suites
if (-not $Fast) {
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

    if ($RemoteLinux) {
        Write-Host "=== [remote-shell ($RemoteLinux, 19-way parallel)] ==="
        $tarExe = (Get-Command 'tar.exe' -ErrorAction Stop).Source
        $scpExe = (Get-Command 'scp.exe' -ErrorAction Stop).Source
        $sshExe = (Get-Command 'ssh.exe' -ErrorAction Stop).Source
        $runId = [Guid]::NewGuid().ToString('N')
        $remoteTar = Join-Path $BuildRoot 'remote-py-payload.tar.gz'
        $remoteDir = "/tmp/owornate-py-test-$runId"
        $remoteArchive = "$remoteDir.tar.gz"
        $remoteSw = [Diagnostics.Stopwatch]::StartNew()
        try {
            if (Test-Path -LiteralPath $remoteTar) { Remove-Item -LiteralPath $remoteTar -Force }
            & $tarExe -czf $remoteTar --exclude '__pycache__' --exclude '*.pyc' --exclude '*.pyo' -C $project src tests standalone widget-host capture plugins assets/widget-host -C $BuildRoot example-packages
            if ($LASTEXITCODE -ne 0) { throw "tar.exe failed with exit code $LASTEXITCODE" }

            & $scpExe -o BatchMode=yes -q $remoteTar ("${RemoteLinux}:${remoteArchive}")
            if ($LASTEXITCODE -ne 0) { throw "scp upload failed with exit code $LASTEXITCODE" }

            $remoteBashLines = @(
                'set -euo pipefail'
                'command -v node >/dev/null 2>&1 || { echo ''Missing node on remote Linux''; exit 127; }'
                "DIR='$remoteDir'"
                "ARCHIVE='$remoteArchive'"
                'cleanup() { rm -rf "$DIR" "$ARCHIVE"; }'
                'trap cleanup EXIT INT TERM'
                'mkdir -p "$DIR/work" "$DIR/logs"'
                'tar -xzf "$ARCHIVE" -C "$DIR"'
                'rm -f "$ARCHIVE"'
                'export PYTHONUTF8=1'
                'JOBS=()'
                'PIDS=()'
                'T0S=()'
                'start_job() {'
                '  local job="$1"'
                '  shift'
                '  local idx="${#JOBS[@]}"'
                '  JOBS+=("$job")'
                '  T0S+=("$(date +%s%3N)")'
                '  mkdir -p "$DIR/work/$idx"'
                '  ( cd "$DIR/work/$idx" && exec "$@" ) > "$DIR/logs/$idx.log" 2>&1 &'
                '  PIDS+=("$!")'
                '}'
                '# Skip module_lifecycle_test.py: compatibility wrapper around runtime_lifecycle_test.py'
                'start_job "alipay_global_controller_test.py" python3 "$DIR/tests/alipay_global_controller_test.py" --package "$DIR/example-packages/alipay-global.owo" --bash /bin/bash'
                'start_job "alipay_tap_controller_test.py" python3 "$DIR/tests/alipay_tap_controller_test.py" --package "$DIR/example-packages/alipay-tap.owo" --bash /bin/bash'
                'start_job "native_capture_test.py" env NATIVE_CAPTURE_BASH=/bin/bash python3 "$DIR/tests/native_capture_test.py"'
                'start_job "runtime_startup_shell_test.py" python3 "$DIR/tests/runtime_startup_shell_test.py" --bash /bin/bash'
                'start_job "runtime_supervisor_shell_test.py" python3 "$DIR/tests/runtime_supervisor_shell_test.py" --bash /bin/bash'
                'start_job "widget_host_test.py" python3 "$DIR/tests/widget_host_test.py" --bash /bin/bash'
                'for sec in orders guards lifecycle thirdparty v3migration idconflict wrappers; do'
                '  start_job "runtime_lifecycle_test.py:$sec" python3 "$DIR/tests/runtime_lifecycle_test.py" --bash /bin/bash --section "$sec"'
                'done'
                'start_job "hide_control_test.js" node "$DIR/tests/hide_control_test.js" /bin/bash'
                'start_job "runtime_systemui_shared_test.js" node "$DIR/tests/runtime_systemui_shared_test.js" /bin/bash'
                'start_job "storage_threshold_test.js" env BASH=/bin/bash node "$DIR/tests/storage_threshold_test.js"'
                'start_job "runtime_v5_test.js:fresh" env OW_RUNTIME_SECTION=fresh node "$DIR/tests/runtime_v5_test.js" /bin/bash'
                'start_job "runtime_v5_test.js:v4" env OW_RUNTIME_SECTION=v4 node "$DIR/tests/runtime_v5_test.js" /bin/bash'
                'start_job "runtime_v5_test.js:previous" env OW_RUNTIME_SECTION=previous node "$DIR/tests/runtime_v5_test.js" /bin/bash'
                'failed=0'
                'failed_indices=()'
                'for i in "${!JOBS[@]}"; do'
                '  job="${JOBS[$i]}"'
                '  pid="${PIDS[$i]}"'
                '  t0="${T0S[$i]}"'
                '  rc=0'
                '  wait "$pid" || rc=$?'
                '  t1="$(date +%s%3N)"'
                '  dur=$(awk -v a="$t0" -v b="$t1" ''BEGIN { printf "%.2f", (b - a) / 1000.0 }'')'
                '  if [ "$rc" -eq 0 ]; then'
                '    echo "PASS $job (${dur}s)"'
                '  else'
                '    echo "FAIL $job (${dur}s) exit=$rc"'
                '    failed=1'
                '    failed_indices+=("$i")'
                '  fi'
                'done'
                'if [ "$failed" -ne 0 ]; then'
                '  for i in "${failed_indices[@]}"; do'
                '    echo "=== LOG: ${JOBS[$i]} ==="'
                '    cat "$DIR/logs/$i.log" || true'
                '  done'
                '  exit 1'
                'fi'
            )
            $remoteBash = ($remoteBashLines -join "`n") + "`n"
            $remoteBashB64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($remoteBash))

            $remoteJobResults = New-Object System.Collections.Generic.List[object]
            $global:LASTEXITCODE = 0
            $prevEap = $ErrorActionPreference
            $ErrorActionPreference = 'Continue'
            try {
                & $sshExe -o BatchMode=yes $RemoteLinux "echo $remoteBashB64 | base64 -d | bash" 2>&1 | ForEach-Object {
                    $line = [string]$_
                    Write-Host $line
                    if ($line -match '^(PASS|FAIL)\s+(\S+)\s+\(([0-9.]+)s\)') {
                        $remoteJobResults.Add([PSCustomObject]@{
                            Status = $matches[1]
                            Job = $matches[2]
                            Seconds = [double]$matches[3]
                        })
                    }
                }
                $sshExit = $LASTEXITCODE
            } finally {
                $ErrorActionPreference = $prevEap
            }
            $remoteSw.Stop()
            if ($sshExit -ne 0) {
                throw "Remote Linux shell suite failed (exit code $sshExit)"
            }
            if ($remoteJobResults.Count -ne 19) {
                throw "Expected 19 remote job results, got $($remoteJobResults.Count)"
            }
            foreach ($jr in $remoteJobResults) {
                $results.Add([PSCustomObject]@{ Suite = ("remote/" + $jr.Job); Seconds = $jr.Seconds })
            }
            Write-Host ("Remote 19-way wall time: {0}s" -f [math]::Round($remoteSw.Elapsed.TotalSeconds, 2))
        } finally {
            if (Test-Path -LiteralPath $remoteTar) {
                Remove-Item -LiteralPath $remoteTar -Force -ErrorAction SilentlyContinue
            }
        }
    } else {
        $pyCwd = Join-Path $BuildRoot 'py-cwd'
        New-Item -ItemType Directory -Force -Path $pyCwd | Out-Null
        Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*_test.py' | Sort-Object Name | ForEach-Object {
            $file = $_.FullName
            $name = $_.Name
            # Skip module_lifecycle_test.py: 10-line compatibility wrapper that delegates via runpy to runtime_lifecycle_test.py
            if ($name -eq 'module_lifecycle_test.py') { return }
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
    @{ Name = 'run-cli-tests.ps1'; Args = @{ JdkHome = $JdkHome; JsonJar = $JsonJar; Python = $Python; PackageFile = $monetPkg; BuildRoot = (Join-Path $BuildRoot 'cli') } },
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

# 6) shared-java public hide-state reader tests
Invoke-Suite 'shared-java/scripts/test.ps1' {
    $global:LASTEXITCODE = 0
    & (Join-Path $project 'shared-java/scripts/test.ps1') -JdkHome $JdkHome -JsonJar $JsonJar -EvidenceRoot (Join-Path $BuildRoot 'shared-java')
}

$totalSw.Stop()
Write-Host ''
Write-Host '=== All Suites Summary ==='
$results | Format-Table -AutoSize | Out-String | Write-Host
Write-Host ("ALL SUITES PASSED: {0} suites (total {1}s)" -f $results.Count, [math]::Round($totalSw.Elapsed.TotalSeconds, 2))
