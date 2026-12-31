#Requires -Version 7.0
<#
Measure cold CLI invocations against stopped, native-only binary trees.
Each process has a fresh JVM and isolated state. No service or Docker engine is required.
#>
[CmdletBinding()]
param(
    [string]$Jar = "$PSScriptRoot/../target/deprudder.jar",
    [ValidateRange(1, 30)][int]$Runs = 3
)

$ErrorActionPreference = 'Stop'
$jarPath = (Resolve-Path -LiteralPath $Jar).Path
$java = (Get-Command java -CommandType Application | Select-Object -First 1).Source
$work = Join-Path "$PSScriptRoot/../tmp" "benchmark-$([guid]::NewGuid())"
$project = [IO.Directory]::CreateDirectory("$work/project").FullName
$homePath = [IO.Directory]::CreateDirectory("$work/home").FullName
$manifest = Join-Path $project 'deprudder.yaml'

function Measure-RuntimeInvocation([int]$Size, [string]$Action, [int]$Run) {
    $process = [Diagnostics.Process]::new()
    $settings = $process.StartInfo
    $settings.UseShellExecute = $false
    $settings.FileName = $java
    $settings.RedirectStandardOutput = $true
    $settings.RedirectStandardError = $true
    $arguments = @('-Xmx128m', '-XX:ActiveProcessorCount=2', "-Duser.home=$homePath",
        '-jar', $jarPath, '-C', $project, $Action, 'n0', '--json')
    foreach ($arg in $arguments) { $settings.ArgumentList.Add($arg) }
    try {
        $clock = [Diagnostics.Stopwatch]::StartNew()
        if (-not $process.Start()) { throw "Failed to start $Action" }
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        [long]$peak = 0
        $cpu = 0
        while (-not $process.WaitForExit(10)) {
            if ($clock.Elapsed.TotalSeconds -gt 60) {
                $process.Kill()
                throw "$Action exceeded 60 seconds for $Size services"
            }
            $process.Refresh()
            try {
                $peak = [Math]::Max($peak, $process.PeakWorkingSet64)
                $cpu = $process.TotalProcessorTime.TotalMilliseconds
            } catch [InvalidOperationException] {
                if (-not $process.HasExited) { throw }
            }
        }
        $clock.Stop()
        if ($IsWindows) { $cpu = $process.TotalProcessorTime.TotalMilliseconds }
        if ($process.ExitCode -ne 0) { throw "$Action failed. $($stderr.Result)" }
        $data = ConvertFrom-Json -InputObject $stdout.Result -AsHashtable
        if ($Action -eq 'plan') {
            if ($data.order.Count -ne $Size -or $data.order[-1] -ne 'n0') { throw 'Incomplete plan' }
        } elseif ($data.Count -ne $Size -or ($data.Values | Where-Object { $_.state -ne 'stopped' })) {
            throw 'Unexpected service status'
        }
        if ($peak -le 0 -or $cpu -le 0) { throw 'Process resource statistics unavailable' }
        [pscustomobject]@{
            Services = $Size
            Action = $Action
            Run = $Run
            WallMs = $clock.ElapsedMilliseconds
            CpuMs = [Math]::Round($cpu)
            PeakMiB = [Math]::Round($peak / 1MB, 1)
        }
    } finally {
        $process.Dispose()
    }
}

try {
    foreach ($count in 10, 50, 120, 512) {
        $lines = for ($i = 0; $i -lt $count; $i++) {
            $children = @(2 * $i + 1; 2 * $i + 2) | Where-Object { $_ -lt $count } | ForEach-Object { "n$_" }
            "  n${i}: {runtime: process, command: [java, -version], depends-on: [$($children -join ', ')]}"
        }
        Set-Content -LiteralPath $manifest -Encoding utf8NoBOM -Value (@("version: '1.0'", 'project: {name: benchmark}', 'services:') + $lines)
        for ($n = 1; $n -le $Runs; $n++) {
            Measure-RuntimeInvocation $count plan $n
            Measure-RuntimeInvocation $count status $n
        }
    }
} finally {
    [IO.File]::Delete($manifest)
    # Only remove our own empty directories.
    foreach ($path in $project, $homePath, $work) { [IO.Directory]::Delete($path, $false) }
}
