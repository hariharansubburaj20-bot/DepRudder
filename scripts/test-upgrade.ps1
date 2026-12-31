# Use disposable version folders only. Leave user PATH, projects and workflows alone.
param(
    [Parameter(Mandatory)][string]$Candidate,
    [string]$LegacyAssets
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$version = ([xml](Get-Content -Raw (Join-Path $PSScriptRoot '..\pom.xml'))).project.version
$work = Join-Path (Split-Path $PSScriptRoot) ('target\upgrade test ' + [guid]::NewGuid().ToString('N'))
$root = Join-Path $work 'CLI'
$old = Join-Path $root '0.5.0\DevSkipper\DevSkipper.exe'
$new = Join-Path $root "$version\DepRudder"
$installer = Join-Path $PSScriptRoot 'install.ps1'
[IO.Directory]::CreateDirectory($work) | Out-Null

function Assert-Launcher([string]$Exe,[string]$Expected) {
    $banner = & $Exe --version
    if ($LASTEXITCODE -or $banner -cne $Expected) { throw "Expected $Expected from $Exe" }
}

if (!$LegacyAssets) {
    $LegacyAssets = Join-Path $work 'legacy'
    New-Item -ItemType Directory -Path $LegacyAssets | Out-Null
    $zip = 'DevSkipper-0.5.0-windows-x64.zip'
    $url = "https://github.com/hariharansubburaj20-bot/DepRudder/releases/download/v0.5.0/$zip"
    Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile (Join-Path $LegacyAssets $zip)
    Set-Content (Join-Path $LegacyAssets 'SHA256SUMS') "4ff74f999fdf080a1ae88af89bd56abc90d0c56d6db6cf2a061ae850c17a1cfb  $zip" -Encoding ascii
}
& $installer -Version 0.5.0 -AssetDirectory $LegacyAssets -InstallRoot $root
Assert-Launcher $old 'DevSkipper 0.5.0'
& $installer -Version $version -AssetDirectory $Candidate -InstallRoot $root
$before = $env:JAVA_HOME
try {
    $env:JAVA_HOME = Join-Path $work 'moved jdk'
    Assert-Launcher "$new\DepRudder.exe" "DepRudder $version"
    Assert-Launcher "$new\DevSkipper.exe" "DepRudder $version"
    & "$new\DepRudder.exe" -C "$new\examples\trading" plan trade-service
    if ($LASTEXITCODE) { throw 'Bundled offline plan failed' }
} finally {
    $env:JAVA_HOME = $before
}
# Uninstall only the fresh preview under the isolated root.
$actual = (Resolve-Path -LiteralPath (Join-Path $root $version)).ProviderPath
if ([IO.Path]::GetDirectoryName($actual) -ne $root -or [IO.Path]::GetFileName($actual) -cne $version) {
    throw 'Unexpected test path'
}
Remove-Item -LiteralPath $actual -Force -Recurse
Assert-Launcher $old 'DevSkipper 0.5.0'
Write-Host 'Windows clean install, upgrade, offline plan, alias, uninstall and rollback passed.'
