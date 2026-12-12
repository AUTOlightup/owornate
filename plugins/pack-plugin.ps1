#requires -Version 5.1
param(
    [Parameter(Mandatory=$true)][string]$PluginDirectory,
    [Parameter(Mandatory=$true)][string]$OutputFile
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression
$directory = (Resolve-Path -LiteralPath $PluginDirectory).Path
$target = [IO.Path]::GetFullPath($OutputFile)
if ([IO.Path]::GetExtension($target) -ne '.owo') { throw 'OutputFile must end in .owo' }
$manifest = Get-Content -LiteralPath (Join-Path $directory 'plugin.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$topKeys = @($manifest.PSObject.Properties.Name)
if ($topKeys -notcontains 'device' -and $topKeys -notcontains 'devices') {
    throw 'plugin.json must declare device or devices'
}
if ($manifest.PSObject.Properties.Name -contains 'statePublisher') {
    if ($manifest.runtime -ne 'app-v1' -or [string]$manifest.statePublisher -cne 'hide-v1') {
        throw 'statePublisher is app-v1 only and must be exactly hide-v1'
    }
}
if ($manifest.runtime -eq 'shell-v1') { $names = @('plugin.json','plugin.sh') }
elseif ($manifest.runtime -eq 'launcher-v1') {
    $idPattern = '^[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?)+$'
    $reservedShortIds = @('monet','widgets','capture','monet.disabled','widgets.disabled','capture.disabled')
    if ($manifest.id.Length -gt 80 -or ![regex]::IsMatch([string]$manifest.id, $idPattern) -or
            $reservedShortIds -contains $manifest.id) {
        throw 'launcher-v1 id must be a safe reverse-domain id and may not use a reserved short id'
    }
    $names = @('plugin.json','hook.js')
    if ($manifest.id -eq 'dev.owornate.monet') { $names += 'theme.jar' }
    $officialIds = @('dev.owornate.monet','dev.owornate.widgets','dev.owornate.capture')
    if ($officialIds -notcontains $manifest.id) {
        if ($manifest.PSObject.Properties.Name -notcontains 'settings' -or
                $null -eq $manifest.settings -or @($manifest.settings).Count -gt 0) {
            throw 'Third-party launcher-v1 settings must be an empty array'
        }
        if ($manifest.PSObject.Properties.Name -contains 'nativeSettings') {
            throw 'Third-party launcher-v1 may not declare nativeSettings'
        }
    }
    $entries = @(Get-ChildItem -LiteralPath $directory -Force)
    $unexpected = @($entries | Where-Object { $_.PSIsContainer -or $names -notcontains $_.Name })
    if ($unexpected.Count -gt 0) {
        throw ('launcher-v1 package may only contain: ' + ($names -join ', '))
    }
} elseif ($manifest.runtime -eq 'app-v1') {
    # Layout: plugin.json, control.sh, page/<files>, and hooks/<target>.js for each declared target.
    $names = @('plugin.json','control.sh')
    $targets = @()
    if ($manifest.PSObject.Properties.Name -contains 'targets') { $targets = @($manifest.targets) }
    if ($targets.Count -gt 3) { throw 'app-v1 targets may contain at most 3 entries' }
    $hookNames = @()
    foreach ($declared in $targets) {
        if ($declared -eq 'launcher') { $hookNames += 'launcher.js' }
        elseif ($declared -eq 'settings') { $hookNames += 'settings.js' }
        elseif ($declared -eq 'systemui') { $hookNames += 'systemui.js' }
        else { throw "Unsupported app-v1 target: $declared" }
    }
    $allowedTop = @('plugin.json','control.sh','page')
    if ($hookNames.Count -gt 0) { $allowedTop += 'hooks' }
    $unexpected = @(Get-ChildItem -LiteralPath $directory -Force | Where-Object {
        $allowedTop -notcontains $_.Name -or ($_.Name -eq 'page' -and !$_.PSIsContainer) -or
        ($_.Name -eq 'hooks' -and !$_.PSIsContainer) -or
        ($_.Name -ne 'page' -and $_.Name -ne 'hooks' -and $_.PSIsContainer) })
    if ($unexpected.Count -gt 0) {
        throw ('app-v1 package may only contain: ' + ($allowedTop -join ', ') + '; found ' + (($unexpected | ForEach-Object { $_.Name }) -join ', '))
    }
    if ($hookNames.Count -gt 0) {
        $hookDir = Join-Path $directory 'hooks'
        $present = @(Get-ChildItem -LiteralPath $hookDir -Force | ForEach-Object { $_.Name } | Sort-Object)
        if (($present -join ',') -ne (($hookNames | Sort-Object) -join ',')) {
            throw ('hooks/ must contain exactly: ' + ($hookNames -join ', '))
        }
        foreach ($hook in $hookNames) { $names += ('hooks/' + $hook) }
    }
    $pageRoot = (Resolve-Path -LiteralPath (Join-Path $directory 'page')).Path
    $segment = '^[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}$'
    $pageFiles = @(Get-ChildItem -LiteralPath $pageRoot -Recurse -Force | Sort-Object FullName)
    $pageCount = 0
    foreach ($item in $pageFiles) {
        $relative = $item.FullName.Substring($pageRoot.Length + 1).Replace('\','/')
        foreach ($part in $relative.Split('/')) {
            if (![regex]::IsMatch($part, $segment)) { throw "Unsupported page path: page/$relative" }
        }
        if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Links are not allowed: page/$relative" }
        if ($item.PSIsContainer) { continue }
        $names += ('page/' + $relative)
        $pageCount++
    }
    if ($pageCount -eq 0) { throw 'app-v1 package requires files under page/' }
    if (!$manifest.page -or !$manifest.page.entry -or $names -notcontains ('page/' + $manifest.page.entry)) {
        throw 'page.entry must name a file under page/'
    }
} else { throw 'Unsupported plugin runtime/id' }
foreach ($name in $names) {
    if (!(Test-Path -LiteralPath (Join-Path $directory $name.Replace('/', '\')) -PathType Leaf)) { throw "Missing $name" }
}
$scriptNames = @('plugin.sh','hook.js','control.sh','hooks/launcher.js','hooks/settings.js','hooks/systemui.js')
$stream = [IO.File]::Open($target, [IO.FileMode]::CreateNew)
try {
    $zip = New-Object IO.Compression.ZipArchive($stream, [IO.Compression.ZipArchiveMode]::Create, $true)
    try {
        foreach ($name in $names) {
            $bytes = [IO.File]::ReadAllBytes((Join-Path $directory $name.Replace('/', '\')))
            if ($name -in $scriptNames -and ($bytes -contains 13 -or ($bytes.Length -gt 2 -and $bytes[0] -eq 239 -and $bytes[1] -eq 187 -and $bytes[2] -eq 191))) {
                throw 'Scripts must use UTF-8 without BOM and LF line endings'
            }
            $entry = $zip.CreateEntry($name)
            $dest = $entry.Open()
            try { $dest.Write($bytes,0,$bytes.Length) } finally { $dest.Dispose() }
        }
    } finally { $zip.Dispose() }
} finally { $stream.Dispose() }
Write-Output $target
# The manager performs the authoritative manifest/package validation before import.
