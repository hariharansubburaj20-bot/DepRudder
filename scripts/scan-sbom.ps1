# Only the database fetch runs with networking. No project data or Docker socket is mounted there.
param(
    [string] $BomPath = (Join-Path $PSScriptRoot '../target/bom.json'),
    [string] $Cache = (Join-Path $PSScriptRoot '../target/trivy')
)
$ErrorActionPreference = 'Stop'
$image = 'aquasec/trivy@sha256:6c905f47039ccead7e05e9c452b9a880e02d5a410d7eb6b70fa71fd9f7f54a36' # 0.77.0
$path = (Resolve-Path -LiteralPath $BomPath).ProviderPath
$bom = Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json
if ($bom.bomFormat -cne 'CycloneDX' -or !$bom.components.Count) { throw 'Expected a nonempty CycloneDX SBOM.' }
$cachePath = [IO.Directory]::CreateDirectory($Cache).FullName
$container = @('run','--rm','--read-only','--tmpfs','/tmp:rw,mode=1777','--cap-drop','ALL',
    '--security-opt','no-new-privileges','--mount',"type=bind,src=$cachePath,dst=/cache")
if ($IsLinux) { $container += @('--user',"$(id -u):$(id -g)") }
$scan = @($image,'sbom','--cache-dir','/cache','--disable-telemetry','--no-progress')
& docker @container @scan --download-db-only
if ($LASTEXITCODE) { throw 'Unable to update vulnerability data.' }

$result = & docker @container --network none --mount "type=bind,src=$path,dst=/bom.json,readonly" @scan `
    --offline-scan --skip-db-update --skip-java-db-update --quiet --format json /bom.json
if ($LASTEXITCODE) { throw 'Trivy could not scan the release SBOM.' }
$report = $result | ConvertFrom-Json
$seen = @($report.Results.Packages.Identifier.PURL)
foreach ($component in $bom.components) {
    if (!$component.purl -or $component.purl -cnotin $seen) {
        throw "Trivy did not recognize $($component.name) $($component.version)."
    }
}
Write-Host "Trivy checked all $($bom.components.Count) dependencies."
$findings = @($report.Results.Vulnerabilities | Where-Object { $_ })
$findings | Format-Table PkgName, InstalledVersion, VulnerabilityID, Severity, FixedVersion -AutoSize
if ($findings.Severity -match '^(HIGH|CRITICAL)$') { throw 'High or critical dependency vulnerabilities found.' }
