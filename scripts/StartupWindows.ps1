# Elapsed time between stable log messages, with no world coordinates or system paths.
param(
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9_-]+$')][string]$RunId,
    [Parameter(Mandatory)][string]$OutputCsv
)
$ErrorActionPreference = 'Stop'
$base = Join-Path $PSScriptRoot "../game-tests/build/1.21.1-neoforge/series/$RunId"
$markers = [ordered]@{
    first = 'ModLauncher running: args'
    launcher = "Launching target 'forgeserverdev'"
    early_game = 'Enabled Gametest Namespaces'
    through_recipes = 'Loaded 1291 recipes'
    through_advancements = ' advancements'
    before_spawn = 'Preparing start region for dimension minecraft:overworld'
    spawn = 'Started game test server'
}
$data = foreach ($row in (Import-Csv -LiteralPath "$base/pairs.csv")) {
    $key = "$($row.trial)-$($row.mode)"
    $lines = Get-Content -LiteralPath "$base-$key/logs/latest.log"
    $record = [ordered]@{trial=$row.trial; order=$row.order; mode=$row.mode; ready_ms=$row.ready_ms}
    $previous = $null
    $remaining = [int]$row.ready_ms
    foreach ($name in $markers.Keys) {
        $entry = $lines | Where-Object { $_.Contains($markers[$name]) } | Select-Object -First 1
        if (!$entry -or $entry -notmatch '(\d{2}:\d{2}:\d{2}\.\d{3})\]') { throw "Missing $name in $key" }
        $time = [int][TimeSpan]::Parse($Matches[1],[Globalization.CultureInfo]::InvariantCulture).TotalMilliseconds
        if ($null -ne $previous) {
            $duration = ($time - $previous + 86400000) % 86400000
            $remaining -= $duration
            if ($remaining -lt 0) { throw "Inconsistent timestamps in $key" }
            $record["$($name)_ms"] = $duration
        }
        $previous = $time
    }
    # Includes process setup before the first message and probe dispatch after the last one.
    $record['outside_ms'] = $remaining
    [pscustomobject]$record
}
$data | Export-Csv -Encoding ascii -LiteralPath $OutputCsv
