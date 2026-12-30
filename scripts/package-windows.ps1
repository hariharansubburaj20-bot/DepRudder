param(
    [string] $Jdk = $env:JAVA_HOME,
    [string] $ExpectedTag,
    [string] $OutputDirectory
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$root = Split-Path -Parent $PSScriptRoot
if (-not $Jdk -or -not (Test-Path -LiteralPath "$Jdk\bin\jpackage.exe")) {
    throw 'Set JAVA_HOME or use -Jdk with the path to a JDK 21 installation.'
}
$env:JAVA_HOME = $Jdk
$env:Path = "$Jdk\bin;$env:Path"
Push-Location $root
try {
    $version = ([xml](Get-Content -Raw -LiteralPath pom.xml)).project.version
    if ($version -cnotmatch '^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(-preview(\.\d+)?)?$') {
        throw 'Use a release version like 0.1.1 in the root pom.xml.'
    }
    # Native Windows version metadata must be numeric. The JAR and launcher retain the full version.
    $nativeVersion = $version.Split('-')[0]
    $tag = "v$version"
    if ($ExpectedTag -and $ExpectedTag -cne $tag) { throw "Tag $ExpectedTag does not match $tag in pom.xml." }
    $changes = Get-Content -Raw -Encoding UTF8 -LiteralPath CHANGELOG.md
    $section = [regex]::Match($changes, "(?ms)^## $([regex]::Escape($version)) - \d{4}-\d{2}-\d{2}\s+(.+?)(?=^## |\z)")
    if (!$section.Success -or !$section.Groups[1].Value.Trim()) { throw "Missing release notes for $version." }
    if (!$OutputDirectory) { $OutputDirectory = "dist\$tag" }
    $dist = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDirectory)
    if (Test-Path -LiteralPath $dist) { throw "Output already exists. Use -OutputDirectory with a new path." }

    & .\mvnw.cmd -B -ntp -Psbom clean verify
    if ($LASTEXITCODE -ne 0) { throw 'Tests or packaging failed.' }
    $jarVersion = & "$Jdk\bin\java.exe" -jar target\deprudder.jar --version
    if ($LASTEXITCODE -ne 0 -or $jarVersion -cne "DepRudder $version") { throw 'Packaged JAR version mismatch.' }

    $staging = Join-Path $root 'target\windows-package'
    $bundle = Join-Path $staging 'DepRudder'
    $inputDir = Join-Path $root 'target\windows-input'
    New-Item -ItemType Directory -Path $inputDir -Force | Out-Null
    Copy-Item -LiteralPath 'target\deprudder.jar' -Destination $inputDir
    $legacy = Join-Path $root 'target\legacy-launcher.properties'
    Set-Content -LiteralPath $legacy -Value 'win-console=true' -Encoding ascii
    # Managed processes need a separate JVM for the supervisor after the CLI exits.
    & "$Jdk\bin\jpackage.exe" --type app-image --name DepRudder --add-launcher "DevSkipper=$legacy" --app-version $nativeVersion --win-console --input $inputDir --dest $staging --main-jar deprudder.jar --main-class dev.devskipper.DevSkipper --add-modules 'java.base,java.compiler,java.desktop,java.naming,java.net.http,java.security.jgss,java.sql,jdk.unsupported,jdk.crypto.ec,jdk.zipfs' --jlink-options '--strip-debug --no-man-pages --no-header-files'
    if ($LASTEXITCODE -ne 0) { throw 'jpackage failed.' }
    if (-not (Test-Path -LiteralPath "$bundle\runtime\bin\java.exe" -PathType Leaf)) {
        throw 'Missing bundled Java launcher for process management.'
    }
    Copy-Item -LiteralPath README.md, LICENSE, CHANGELOG.md, SECURITY.md -Destination $bundle
    Copy-Item -LiteralPath 'scripts\Try DepRudder.cmd' -Destination $bundle
    New-Item -ItemType Directory -Path "$bundle\examples\trading\trade-service" -Force | Out-Null
    Copy-Item -LiteralPath 'examples\trading\compose.yaml','examples\trading\devskipper.yaml' -Destination "$bundle\examples\trading"
    foreach ($file in @('pom.xml','Dockerfile','.dockerignore','src')) {
        Copy-Item -LiteralPath "examples\trading\trade-service\$file" -Destination "$bundle\examples\trading\trade-service" -Recurse
    }
    Copy-Item -LiteralPath docs -Destination "$bundle\docs" -Recurse
    Copy-Item -LiteralPath 'examples\native' -Destination "$bundle\examples\native" -Recurse
    $exeVersion = & "$bundle\DepRudder.exe" --version
    if ($LASTEXITCODE -ne 0 -or $exeVersion -cne "DepRudder $version") { throw 'Windows version mismatch.' }
    & "$bundle\DepRudder.exe" -C "$bundle\examples\trading" plan trade-service
    if ($LASTEXITCODE -ne 0) { throw 'Packaged application failed its offline smoke test.' }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    New-Item -ItemType Directory -Path $dist | Out-Null
    $zip = "$dist\DepRudder-$version-windows-x64.zip"
    $jar = "$dist\deprudder-$version.jar"
    $sbom = "$dist\deprudder-$version.cdx.json"
    [System.IO.Compression.ZipFile]::CreateFromDirectory($bundle, $zip,
        [System.IO.Compression.CompressionLevel]::Optimal, $true)
    Copy-Item -LiteralPath 'target\deprudder.jar' -Destination $jar
    $bom = Get-Content -LiteralPath 'target\bom.json' -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($bom.bomFormat -cne 'CycloneDX' -or $bom.metadata.component.name -cne 'deprudder' -or
        $bom.metadata.component.version -cne $version -or -not $bom.components.Count) {
        throw 'Missing dependencies or incorrect CLI identity in release SBOM.'
    }
    Copy-Item -LiteralPath 'target\bom.json' -Destination $sbom
    $digests = foreach ($asset in @($jar,$zip,$sbom)) {
        $hash = (Get-FileHash -LiteralPath $asset -Algorithm SHA256).Hash.ToLowerInvariant()
        "$hash  $([System.IO.Path]::GetFileName($asset))"
    }
    [System.IO.File]::WriteAllText("$dist\SHA256SUMS", ($digests -join [char]10) + [char]10)
    [System.IO.File]::WriteAllText("$dist\release-notes.md", $section.Groups[1].Value.Trim())
    $testRoot = Join-Path $staging 'test install'
    & "$PSScriptRoot\install.ps1" -Version $version -AssetDirectory $dist -InstallRoot $testRoot
    $installed = Join-Path $testRoot "$version\DepRudder"
    $aliasVersion = & "$installed\DevSkipper.exe" --version
    if ($LASTEXITCODE -or $aliasVersion -cne $exeVersion) { throw 'Legacy launcher failed.' }
    $preview = & "$installed\DepRudder.exe" -C "$installed\examples\trading" sync --offline --dry-run
    if ($LASTEXITCODE -or ($preview | ConvertFrom-Json).services.Count -ne 3) { throw 'Installed sync preview failed.' }
    $report = & "$installed\DepRudder.exe" -C "$installed\examples\trading" doctor --offline --json
    if ($LASTEXITCODE -or ($report | ConvertFrom-Json).schema -ne 'devskipper.doctor.v1') { throw 'Installed doctor failed.' }
    & "$installed\DepRudder.exe" -C "$installed\examples\trading" setup --dry-run
    if ($LASTEXITCODE) { throw 'Setup preview failed.' }
    & "$Jdk\bin\java.exe" -cp $jar "$PSScriptRoot\RuntimeSmoke.java" "$installed\DepRudder.exe"
    if ($LASTEXITCODE) { throw 'Installed native runtime acceptance failed.' }
    Write-Host "Ready in $dist"
} finally {
    Pop-Location
}
