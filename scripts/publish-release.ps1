# Run in GitHub Actions after package-windows.ps1 has verified the Maven version.
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$PSNativeCommandUseErrorActionPreference = $true
$tag = $env:GITHUB_REF_NAME
$repo = $env:GITHUB_REPOSITORY
if ($env:GITHUB_REF_TYPE -cne 'tag' -or $tag -cnotmatch '^v([0-9]+\.[0-9]+\.[0-9]+(?:-preview(?:\.[0-9]+)?)?)(-verify)?$') {
    throw 'Expected a stable, preview or rehearsal tag.'
}
$version = $Matches[1]
$rehearsal = $tag.EndsWith('-verify')
$prerelease = $version.Contains('-preview')
if ($prerelease -and $rehearsal) { throw 'A rehearsal requires a stable version.' }
$flags = if ($prerelease) { @('--prerelease','--latest=false') } else { @() }
$dir = "dist/v$version"
$artifacts = @("deprudder-$version.jar", "DepRudder-$version-windows-x64.zip", "deprudder-$version.cdx.json", 'SHA256SUMS')
$paths = @($artifacts | ForEach-Object { Join-Path $dir $_ })
$expected = @{}
foreach ($file in $artifacts) {
    $hash = (Get-FileHash -LiteralPath "$dir/$file" -Algorithm SHA256).Hash.ToLowerInvariant()
    $expected[$file] = "sha256:$hash"
    if ($file -ne 'SHA256SUMS' -and (Get-Content -LiteralPath "$dir/SHA256SUMS") -cnotcontains "$hash  $file") {
        throw "Incorrect local checksum for $file"
    }
}

function Assert-TagCommit {
    $commit = gh api "repos/$repo/commits/$tag" --jq '.sha'
    if ($commit -cne (git rev-parse HEAD)) { throw 'The remote tag changed during the build.' }
}

function Get-TagRelease {
    $releases = gh api "repos/$repo/releases?per_page=100" | ConvertFrom-Json
    $releases | Where-Object { $_.tag_name -ceq $tag }
}

# An interrupted POST can leave a complete draft. Inspect it before retrying.
# Never overwrite an existing upload or publish an unverified draft.
Assert-TagCommit
for ($attempt = 1; $attempt -le 3; $attempt++) {
    try {
        gh release create $tag --repo $repo --verify-tag --draft @flags --title "DepRudder $tag" --notes-file "$dir/release-notes.md" @paths
        break
    } catch {
        Start-Sleep -Seconds (2 * $attempt)
        Assert-TagCommit
        $found = @(Get-TagRelease)
        if ($found.Count) {
            if ($found.Count -ne 1 -or !$found[0].draft) { throw "Release already exists for $tag. Nothing overwritten." }
            break
        }
        if ($attempt -eq 3) { throw }
        Write-Warning "No release exists after failed draft creation. Retrying for $tag."
    }
}
$draft = @(Get-TagRelease | Where-Object { $_.draft })
if ($draft.Count -ne 1 -or $draft[0].assets.Count -ne $artifacts.Count) {
    throw "Expected one draft with exactly $($artifacts.Count) assets."
}
if ($draft[0].name -cne "DepRudder $tag" -or $draft[0].prerelease -ne $prerelease -or
    (Compare-Object -ReferenceObject $artifacts -DifferenceObject @($draft[0].assets.name) -CaseSensitive)) {
    throw 'Unexpected draft identity, channel or filenames.'
}
foreach ($asset in $draft[0].assets) {
    if (!$expected.ContainsKey($asset.name) -or $asset.state -ne 'uploaded' -or $asset.digest -cne $expected[$asset.name]) {
        throw "GitHub asset verification failed for $($asset.name). The release remains a draft."
    }
    Write-Host "Verified $($asset.name)"
}
if ($rehearsal) {
    Write-Host "Rehearsal complete for $tag. Leaving the release unpublished."
    return
}
Assert-TagCommit
gh release edit $tag --repo $repo --draft=false @flags
gh release view $tag --repo $repo --json url --jq '.url'
