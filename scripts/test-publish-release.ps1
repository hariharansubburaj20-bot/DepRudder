# Exercise the publishing decision with a fake GitHub CLI and tiny local files.
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$work = Join-Path $PSScriptRoot "../target/publish-test-$([guid]::NewGuid())"
$payload = 'dist/v1.2.3'
$report = [System.Collections.Generic.List[string]]::new()
$env:GITHUB_REPOSITORY = 'testing/example'
$env:GITHUB_REF_TYPE = 'tag'

function Invoke-TestGitHub {
    $command = $args -join ' '
    if ($args[0] -eq 'release' -and $args[1] -in @('create','edit')) {
        $isPreview = $env:GITHUB_REF_NAME.Contains('-preview')
        if (($args -contains '--prerelease') -ne $isPreview -or ($args -contains '--latest=false') -ne $isPreview) {
            throw 'Preview flags do not match the tag.'
        }
    }
    if ($command -like 'api */commits/*') { return (git rev-parse HEAD) }
    if ($command -like 'release create *' -and $args -contains '--draft' -and $args -contains '--verify-tag') {
        if ($simulate -eq 'unavailable' -and !$report.Count) {
            $report.Add('failed')
            throw 'Simulated server error'
        }
        $report.Add('draft')
        if ($simulate -eq 'lost-response') { throw 'Simulated lost response' }
        return
    }
    if ($command -like 'api */releases?per_page=*') {
        if ($simulate -eq 'unavailable' -and $report.Count -eq 1) { return '[]' }
        $assets = foreach ($file in Get-ChildItem -LiteralPath $payload -File) {
            $hash = (Get-FileHash -LiteralPath $file.FullName).Hash.ToLowerInvariant()
            @{ name = $file.Name; state = 'uploaded'; digest = "sha256:$hash" }
        }
        if ($badDigest) { $assets[0].digest = 'sha256:incorrect' }
        return ConvertTo-Json -Depth 5 -InputObject @(@{ tag_name = $env:GITHUB_REF_NAME; name = "DepRudder $env:GITHUB_REF_NAME"; prerelease = $env:GITHUB_REF_NAME.Contains('-preview'); draft = $true; assets = $assets })
    }
    if ($command -like 'release edit *' -and $args -contains '--draft=false') {
        $report.Add('publish')
        return
    }
    if ($command -like 'release view *') { return }
    throw "Unexpected GitHub command $command"
}

Set-Alias -Scope Local -Name gh -Value Invoke-TestGitHub
New-Item -ItemType Directory -Path $work | Out-Null
Push-Location $work
try {
    New-Item -ItemType Directory -Path $payload | Out-Null
    foreach ($name in @('deprudder-1.2.3.jar', 'DepRudder-1.2.3-windows-x64.zip', 'deprudder-1.2.3.cdx.json')) {
        Set-Content -LiteralPath "$payload/$name" -Value $name
        $hash = (Get-FileHash -LiteralPath "$payload/$name").Hash.ToLowerInvariant()
        Add-Content -LiteralPath "$payload/SHA256SUMS" -Value "$hash  $name"
    }
    $simulate = ''
    $badDigest = $false
    $env:GITHUB_REF_NAME = 'v1.2.3-verify'
    & "$PSScriptRoot/publish-release.ps1"
    if (($report -join ',') -ne 'draft') { throw 'A rehearsal must stop at a draft' }

    $report.Clear()
    $env:GITHUB_REF_NAME = 'v1.2.3'
    & "$PSScriptRoot/publish-release.ps1"
    if (($report -join ',') -ne 'draft,publish') { throw 'A verified stable release must publish' }

    $report.Clear()
    $simulate = 'unavailable'
    & "$PSScriptRoot/publish-release.ps1"
    if (($report -join ',') -ne 'failed,draft,publish') { throw 'Missing draft must be retried' }
    $report.Clear()
    $simulate = 'lost-response'
    & "$PSScriptRoot/publish-release.ps1"
    if (($report -join ',') -ne 'draft,publish') { throw 'Ambiguous success created a duplicate' }
    $report.Clear()
    $simulate = ''
    $badDigest = $true
    try {
        & "$PSScriptRoot/publish-release.ps1"
        throw 'An invalid digest was accepted'
    } catch {
        if ($_.Exception.Message -notlike 'GitHub asset verification failed*') { throw }
    }
    if (($report -join ',') -ne 'draft') { throw 'A failed check must leave the release unpublished' }
    $report.Clear()
    Add-Content -LiteralPath "$payload/deprudder-1.2.3.cdx.json" -Value damaged
    try {
        & "$PSScriptRoot/publish-release.ps1"
        throw 'An invalid SBOM was accepted'
    } catch {
        if ($_.Exception.Message -cne 'Incorrect local checksum for deprudder-1.2.3.cdx.json') { throw }
    }
    if ($report.Count) { throw 'Bad local checksums must fail before publishing any files' }
    $badDigest = $false
    $payload = 'dist/v1.2.3-preview'
    New-Item -ItemType Directory -Path $payload | Out-Null
    foreach ($name in @('deprudder-1.2.3-preview.jar','DepRudder-1.2.3-preview-windows-x64.zip','deprudder-1.2.3-preview.cdx.json')) {
        Set-Content -LiteralPath "$payload/$name" -Value $name
        $hash = (Get-FileHash -LiteralPath "$payload/$name").Hash.ToLowerInvariant()
        Add-Content -LiteralPath "$payload/SHA256SUMS" -Value "$hash  $name"
    }
    $env:GITHUB_REF_NAME = 'v1.2.3-preview'
    & "$PSScriptRoot/publish-release.ps1"
    if (($report -join ',') -ne 'draft,publish') { throw 'Verified preview must publish as a prerelease' }
    Write-Host 'Publishing checks passed.'
} finally {
    Pop-Location
}
