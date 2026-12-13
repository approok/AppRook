# Run with PowerShell 7 from any directory.
param(
    [ValidatePattern('^[0-9a-f]{40}$')]
    [string]$Base
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$index = Join-Path $root 'docs/developer/README.md'
$project = ([xml](Get-Content -Raw -LiteralPath (Join-Path $root 'pom.xml'))).project

if (!(Get-Content -Raw -LiteralPath $index).Contains("AppRook $($project.version) source tree")) {
    throw 'Check the source version on the developer documentation home page.'
}

# Check Markdown links in the authored pages. Source links may point to files or package directories.
function Get-Headings([string]$file) {
    $insideCode = $false
    foreach ($line in Get-Content -LiteralPath $file) {
        if ($line -match '^\s*\x60{3}') { $insideCode = !$insideCode; continue }
        if (!$insideCode -and $line -match '^#{1,6}\s+(.+)$') {
            $Matches[1].Trim().ToLowerInvariant() -replace '[^\p{L}\p{N}_ -]', '' -replace ' ', '-'
        }
    }
}

$pages = @((Join-Path $root 'README.md'), (Join-Path $root 'CONTRIBUTING.md'), (Join-Path $root 'SECURITY.md'))
$pages += @(Get-ChildItem -Recurse -File -Filter '*.md' -LiteralPath (Split-Path $index) |
    ForEach-Object FullName)
if ($Base) {
    $changes = git -C $root diff --no-renames --diff-filter=AM --name-only -z $Base HEAD -- '*.md'
    if ($LASTEXITCODE -ne 0) { throw 'Cannot read the changed Markdown files.' }
    foreach ($name in (($changes -join "`n") -split "`0")) {
        if ($name) { $pages += Join-Path $root $name }
    }
}
$pages = @($pages | Sort-Object -Unique)
$headings = @{}
$count = 0
foreach ($page in $pages) {
    $body = Get-Content -Raw -LiteralPath $page
    $prose = [regex]::Replace($body, '(?ms)^\s*\x60{3}[^\r\n]*\r?\n.*?^\s*\x60{3}\s*$', '')
    foreach ($match in [regex]::Matches($prose, '\[[^\]\r\n]+\]\(([^)\s]+)\)')) {
        $href = $match.Groups[1].Value
        if ($href -match '^[a-z]+:') { continue }
        $path, $anchor = $href -split '#', 2
        $target = if ($path) { Join-Path (Split-Path $page) ([Uri]::UnescapeDataString($path)) } else { $page }
        if (!(Test-Path -LiteralPath $target)) { throw "Missing target in $page -> $href" }
        if ($anchor -and $target -like '*.md') {
            if (!$headings.ContainsKey($target)) { $headings[$target] = @(Get-Headings $target) }
            if ($anchor -cnotin $headings[$target]) { throw "Missing heading in $page -> $href" }
        }
        $count++
    }
}
"Verified $count local links across $($pages.Count) pages."
