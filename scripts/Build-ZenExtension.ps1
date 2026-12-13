# Build an unsigned Firefox/Zen extension. Each installation requires approval in Pairly.
param([string]$Output, [string]$Version)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$source = Join-Path $root 'browser-extension'
if (-not $Output) { $Output = Join-Path $root 'artifacts\browser\pairly-zen.xpi' }

$gecko = [ordered]@{ id = 'pairly@pairly.dev'; strict_min_version = '115.0'; data_collection_permissions = @{ required = @('none') } }
$chromium = Get-Content (Join-Path $source 'manifest.json') -Raw | ConvertFrom-Json
$manifest = [ordered]@{
    manifest_version = 2
    name = $chromium.name
    description = $chromium.description
    # Each signed upload needs a new version: releases use their own number.
    version = if ($Version) { $Version } else { $chromium.version }
    browser_specific_settings = @{ gecko = $gecko }
    permissions = @('tabs', 'contextMenus', 'alarms', 'storage', '<all_urls>')
    background = @{ scripts = @('background.js'); persistent = $true }
    content_scripts = @(@{ matches = @('http://*/*', 'https://*/*'); js = @('content.js'); all_frames = $true; run_at = 'document_idle' })
    browser_action = @{ default_popup = 'popup.html'; default_title = $chromium.action.default_title; default_icon = $chromium.action.default_icon }
    icons = $chromium.icons
}

$files = [ordered]@{
    'manifest.json' = ($manifest | ConvertTo-Json -Depth 6)
    # Firefox's chrome.* is callback-based; the scripts await the calls, which browser.* supports.
    'background.js' = (Get-Content (Join-Path $source 'background.js') -Raw) -replace '\bchrome\.', 'browser.'
    'content.js' = (Get-Content (Join-Path $source 'content.js') -Raw) -replace '\bchrome\.', 'browser.'
    'popup.html' = Get-Content (Join-Path $source 'popup.html') -Raw
    'popup.js' = Get-Content (Join-Path $source 'popup.js') -Raw
}

New-Item -ItemType Directory -Force (Split-Path -Parent $Output) | Out-Null
if (Test-Path $Output) { Remove-Item $Output -Force }
Add-Type -AssemblyName System.IO.Compression
$stream = [IO.File]::Open($Output, [IO.FileMode]::CreateNew)
$zip = New-Object System.IO.Compression.ZipArchive($stream, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    $utf8 = New-Object System.Text.UTF8Encoding($false)
    foreach ($name in $files.Keys) {
        $writer = New-Object IO.StreamWriter($zip.CreateEntry($name).Open(), $utf8)
        $writer.Write($files[$name])
        $writer.Dispose()
    }
    # Entry names use forward slashes: Firefox rejects archives with backslashes.
    foreach ($icon in Get-ChildItem (Join-Path $source 'icons') -File) {
        $entry = $zip.CreateEntry("icons/$($icon.Name)").Open()
        $bytes = [IO.File]::ReadAllBytes($icon.FullName)
        $entry.Write($bytes, 0, $bytes.Length)
        $entry.Dispose()
    }
} finally {
    $zip.Dispose()
    $stream.Dispose()
}
Write-Host "Zen extension: $Output"
