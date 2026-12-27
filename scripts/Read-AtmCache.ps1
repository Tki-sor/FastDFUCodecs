# Parse an already completed menu trial. Retain the original probe time across log rollover.
param([Parameter(Mandatory)][string]$GameDir,[Parameter(Mandatory)][int]$Round)
$ErrorActionPreference='Stop'
$game=(Get-Item -LiteralPath $GameDir).FullName
$out=Join-Path $game "trials/$Round"
if (!(Test-Path -LiteralPath "$game/.fastdfu-test") -or (Test-Path -LiteralPath "$out/summary.csv")) { throw 'Expected an unreported trial' }
$meta=ConvertFrom-StringData -StringData (Get-Content -LiteralPath "$out/manifest.txt" -Encoding ascii -Raw)
if ($meta.exit_code -cne '0' -or $meta.round -ne "$Round") {throw 'Client did not finish cleanly'}
$before=[long]$meta.cache_before_bytes
$after=[long]$meta.cache_after_bytes
$cacheHash=$meta.cache_after_sha256
$start=$meta.start
$modHash=$meta.mod_sha256
$probeHash=$meta.probe_sha256
function Read-TrialStage([string]$Lines,[string]$Name) {
    $m=[regex]::Match($Lines,'(\d\d:\d\d:\d\d\.\d\d\d)\].*?'+$Name)
    if (!$m.Success) {throw "Missing stage $Name in $out/latest.log"}
    [int][TimeSpan]::Parse($m.Groups[1].Value,[Globalization.CultureInfo]::InvariantCulture).TotalMilliseconds
}
function Get-TrialDuration([int]$From,[int]$To) {
    ($To-$From+86400000)%86400000
}
$events=Get-Content -LiteralPath "$out/probe.txt" -Encoding utf8
$menu=@($events -match '^\d+ menu$')
$constructor=@($events -match '^\d+ constructor$')
if ($menu.Count -ne 1 -or $constructor.Count -ne 1 -or !($events -match '^\d+ menu_only$') -or
    ($events -match '^\d+ (failed|open|stats)\b') -or !($events -match ' hook BitSetDiscreteVoxelShape fastdfu\$join=true$')) {
    throw "Incomplete menu or missing voxel join hook in $out"
}
$log=(Select-String -LiteralPath "$out/latest.log" -Encoding utf8 -Pattern 'ModLauncher running: args|Launching target .*forgeclient|reached bootstrap stage|Vanilla bootstrap took|Game took').Line -join [Environment]::NewLine
if ($log -notmatch 'ModLauncher running: args') {
    # A launch across midnight can roll the first part of latest.log into a .gz.
    # Use the same process's debug log only if its exact menu and constructor stamps agree.
    $debug=Join-Path $game 'logs/debug.log'
    foreach ($mark in $menu[0],$constructor[0]) {
        if (!(Select-String -LiteralPath $debug -SimpleMatch "FastDfuTest $mark" -Quiet)) { throw 'Cannot match the rolled log to this trial' }
    }
    $log=(Select-String -LiteralPath $debug -Encoding utf8 -Pattern 'ModLauncher running: args|Launching target .*forgeclient|reached bootstrap stage|Vanilla bootstrap took|Game took').Line -join [Environment]::NewLine
    'stage_source=debug'|Add-Content -LiteralPath "$out/manifest.txt" -Encoding ascii
}
$boot=Read-TrialStage $log 'ModLauncher running: args'
$target=Read-TrialStage $log 'Launching target .*forgeclient'
$begin=Read-TrialStage $log 'reached bootstrap stage'
$end=Read-TrialStage $log 'Vanilla bootstrap took'
$done=Read-TrialStage $log 'Game took'
$summary=[pscustomobject]@{
    round=$Round; start=$start; java=$meta.java
    menu_ms=[int]$menu[0].Split(' ')[0]; probe_constructor_ms=[int]$constructor[0].Split(' ')[0]
    loader_ms=(Get-TrialDuration $boot $target); pre_bootstrap_ms=(Get-TrialDuration $target $begin)
    bootstrap_ms=(Get-TrialDuration $begin $end); post_bootstrap_ms=(Get-TrialDuration $end $done)
    hooks=@($events -match ' hook .*true$').Count
    cache_before_bytes=$before; cache_after_bytes=$after; cache_after_sha256=$cacheHash
    mod_sha256=$modHash; probe_sha256=$probeHash
}
$summary | Export-Csv -NoClobber -LiteralPath "$out/summary.csv" -Encoding utf8NoBOM
$summary
