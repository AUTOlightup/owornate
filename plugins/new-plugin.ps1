#requires -Version 5.1
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$PluginDirectory,
    [Parameter(Mandatory = $true)]
    [string]$Id,
    [Parameter(Mandatory = $true)]
    [string]$Name,
    [ValidateSet('shell-v1', 'launcher-v1', 'app-v1')]
    [string]$Runtime = 'shell-v1',
    [ValidateSet('launcher', 'settings', 'systemui')]
    [string[]]$Targets = @(),
    [string]$UpdateUrl
)

$ErrorActionPreference = 'Stop'
if ($Runtime -ne 'app-v1' -and $Targets.Count -gt 0) {
    throw 'Targets 仅用于 app-v1'
}
if ($Targets.Count -gt 3 -or @($Targets | Select-Object -Unique).Count -ne $Targets.Count) {
    throw 'Targets 最多 3 项且不能重复'
}

$target = [IO.Path]::GetFullPath($PluginDirectory)
if (Test-Path -LiteralPath $target) {
    throw "目标目录已存在: $target"
}

$runtimeDirectories = @()
switch ($Runtime) {
    'app-v1' {
        $template = Join-Path $PSScriptRoot 'examples/page-demo'
        $runtimeFiles = @('plugin.json', 'control.sh')
        $runtimeDirectories = @('page')
        $description = '页面示例：包内离线页面、页面配置、应用列表和声明式操作。请修改 page/ 中的页面、plugin.json 的 operations 与 control.sh；页面只能调用声明过的操作，启停仍由管理器页头完成。'
    }
    'shell-v1' {
        $template = Join-Path $PSScriptRoot 'examples/screen-timeout'
        $runtimeFiles = @('plugin.json', 'plugin.sh')
        $description = '熄屏时长示例：启用后设置系统熄屏时长，停用时恢复首次启用前的值。请修改 plugin.json 与 plugin.sh，实现你自己的功能；修改后仍须保证停用能恢复本插件拥有的系统改动。'
    }
    'launcher-v1' {
        $template = Join-Path $PSScriptRoot 'examples/launcher-keep-awake'
        $runtimeFiles = @('plugin.json', 'hook.js')
        $description = '桌面调试常亮示例：在 Launcher 返回或离开时设置或移除窗口常亮。请修改 plugin.json 与 hook.js；Hook 已在 Java.perform 上下文运行，异步错误使用 plugin.report(error)。'
    }
}
if (!(Test-Path -LiteralPath $template -PathType Container)) {
    throw "找不到 $Runtime 示例模板: $template"
}

$idPattern = '^[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?)+$'
$reservedIds = @(
    'monet', 'widgets', 'capture',
    'dev.owornate.monet', 'dev.owornate.widgets', 'dev.owornate.capture'
)
if ($Id.Length -gt 80 -or ![regex]::IsMatch($Id, $idPattern) -or
        $reservedIds -contains $Id -or
        ($Runtime -eq 'launcher-v1' -and $Id -in @('monet.disabled','widgets.disabled','capture.disabled'))) {
    throw 'Id 必须是生产清单支持的 1-80 字符小写反向域名，且不能占用内置模块 ID'
}
if ([string]::IsNullOrWhiteSpace($Name) -or $Name.Length -gt 60) {
    throw 'Name 必须是非空白字符串，最多 60 个字符'
}

$hasUpdateUrl = $PSBoundParameters.ContainsKey('UpdateUrl') -and
    ![string]::IsNullOrEmpty($UpdateUrl)
if ($hasUpdateUrl) {
    $uri = $null
    if ($UpdateUrl.Length -gt 2048 -or $UpdateUrl -match '[\s\x00-\x1F\x7F]' -or
            $UpdateUrl.Contains('#') -or
            ![Uri]::TryCreate($UpdateUrl, [UriKind]::Absolute, [ref]$uri) -or
            $uri.Scheme -ne 'https' -or [string]::IsNullOrEmpty($uri.Host) -or
            ![string]::IsNullOrEmpty($uri.UserInfo) -or
            $uri.OriginalString -notmatch '^https://') {
        throw 'UpdateUrl 必须是不含用户信息和 fragment 的 HTTPS URL，最多 2048 字符'
    }
}

$created = $false
$createdFiles = New-Object Collections.Generic.List[string]
try {
    New-Item -ItemType Directory -Path $target | Out-Null
    $created = $true
    foreach ($fileName in $runtimeFiles) {
        Copy-Item -LiteralPath (Join-Path $template $fileName) -Destination $target
        $createdFiles.Add($fileName)
    }
    foreach ($directoryName in $runtimeDirectories) {
        Copy-Item -LiteralPath (Join-Path $template $directoryName) -Destination $target -Recurse
        $createdFiles.Add($directoryName)
    }

    $manifestPath = Join-Path $target 'plugin.json'
    $manifest = Get-Content -LiteralPath $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
    $manifest.runtime = $Runtime
    $manifest.id = $Id
    $manifest.name = $Name
    $manifest.description = $description
    $manifest.versionName = '1.0.0'
    $manifest.versionCode = 1
    if ($Runtime -eq 'launcher-v1' -or $Runtime -eq 'app-v1') {
        $manifest.settings = @()
        $manifest.PSObject.Properties.Remove('nativeSettings')
    }
    if ($Runtime -eq 'app-v1' -and $Targets.Count -gt 0) {
        $manifest | Add-Member -NotePropertyName targets -NotePropertyValue @($Targets) -Force
        $hookDirectory = Join-Path $target 'hooks'
        New-Item -ItemType Directory -Path $hookDirectory | Out-Null
        $createdFiles.Add('hooks')
        foreach ($declared in $Targets) {
            $hookFile = Join-Path $hookDirectory ($declared + '.js')
            $hookBody = "// Generated $declared app-v1 Hook. This file is the factory body; plugin is {id,context,report}.`n" +
                "// Keep initialization idempotent and report only operational failures through plugin.report(error).`n"
            [IO.File]::WriteAllText($hookFile, $hookBody, (New-Object Text.UTF8Encoding($false)))
        }
    }
    if ($hasUpdateUrl) {
        if ($manifest.PSObject.Properties['updateUrl']) {
            $manifest.updateUrl = $UpdateUrl
        }
        else {
            $manifest | Add-Member -NotePropertyName updateUrl -NotePropertyValue $UpdateUrl
        }
    }
    else {
        $manifest.PSObject.Properties.Remove('updateUrl')
    }

    $json = $manifest | ConvertTo-Json -Depth 10
    $json = $json.Replace("`r`n", "`n").Replace("`r", "`n") + "`n"
    $utf8NoBom = New-Object Text.UTF8Encoding($false)
    [IO.File]::WriteAllText($manifestPath, $json, $utf8NoBom)

    foreach ($fileName in $runtimeFiles) {
        $bytes = [IO.File]::ReadAllBytes((Join-Path $target $fileName))
        if ($bytes.Length -gt 2 -and $bytes[0] -eq 0xEF -and
                $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
            throw "$fileName 不能带 UTF-8 BOM"
        }
        if ($bytes -contains 13) {
            throw "$fileName 必须使用 LF 换行"
        }
    }
    if ($Targets.Count -gt 0) {
        foreach ($declared in $Targets) {
            $relative = "hooks/$declared.js"
            $bytes = [IO.File]::ReadAllBytes((Join-Path $target $relative.Replace('/', '\')))
            if ($bytes -contains 13) { throw "$relative 必须使用 LF 换行" }
        }
    }

    Write-Output $target
}
catch {
    foreach ($fileName in $createdFiles) {
        $file = Join-Path $target $fileName
        if (Test-Path -LiteralPath $file -PathType Leaf) {
            Remove-Item -LiteralPath $file -Force -ErrorAction SilentlyContinue
        }
        elseif (($runtimeDirectories -contains $fileName -or $fileName -eq 'hooks') -and (Test-Path -LiteralPath $file -PathType Container)) {
            Remove-Item -LiteralPath $file -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
    if ($created -and (Test-Path -LiteralPath $target -PathType Container) -and
            @(Get-ChildItem -LiteralPath $target -Force).Count -eq 0) {
        Remove-Item -LiteralPath $target -Force -ErrorAction SilentlyContinue
    }
    throw
}

