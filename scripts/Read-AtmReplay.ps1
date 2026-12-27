# Read the two post-menu diagnostic clients separately from all startup measurements.
param(
    [Parameter(Mandatory)][string]$Root,
    [string]$OutputDirectory=(Join-Path $PSScriptRoot '../docs/evidence/0.1.6')
)
$ErrorActionPreference='Stop'
$timer=(Get-FileHash -LiteralPath "$PSScriptRoot/../build/atm/wrapper.jar").Hash
$baseline=$null
$summaries=@()
$rows=foreach ($v in 5,6) {
    $game="$Root/wrap$v"
    $jar="$PSScriptRoot/../build/libs/fastdfucodecs-0.1.$v-experimental+1.21.1-neoforge.jar"
    $expected=(Get-FileHash -LiteralPath $jar).Hash
    $meta=Get-Content -LiteralPath "$game/manifest.txt"
    $events=Get-Content -LiteralPath "$game/probe.txt"
    $menu=@($events -cmatch '^\d+ menu$')
    $run=@($events -cmatch '^\d+ wrappers ')
    if ($meta -cnotcontains "mod_sha256=$expected" -or $meta -cnotcontains "probe_sha256=$timer" -or
        $meta -cnotcontains 'record=False menu_only=True reloads=1' -or $menu.Count -ne 1 -or $run.Count -ne 1 -or
        [long]$run[0].Split(' ')[0] -le [long]$menu[0].Split(' ')[0]) {throw "Invalid wrapper trial $v"}
    $data=@{}
    foreach ($field in ($run[0].Split(' ') | Select-Object -Skip 2)) {
        $k,$val=$field.Split('=',2)
        if ($k -cnotmatch '^[a-zA-Z]+$' -or $val -cnotmatch '^[a-zA-Z0-9.$,*_<>-]+$') {throw "Unexpected wrapper field $k"}
        $data.Add($k,$val)
    }
    $summaries+="version=0.1.$v "+($run[0] -replace '^\d+ wrappers ','')
    foreach ($name in 'missingKeys','duplicateKeys','duplicateStateKeys','extraPipeKeys','noCT','noPipe',
            'repeatedCT','repeatedPipe','unexpected','cycles','nullBase','missingModel','orderMismatches') {
        if ($data[$name] -cne '0'){ Write-Warning "0.1.$v $name=$($data[$name])" }
    }
    foreach ($name in 'normalizedChain','otherByKey','baseHash','replayKeys','orderBlocks','orderChecks') {
        if (!$data[$name]){ throw "Missing $name" }
        if ($baseline -and $baseline[$name] -cne $data[$name]) {Write-Warning "$name differs between runs"}
    }
    if (!$baseline) { $baseline=$data }
    if (!$data.replayKeys -or $data.replayKeys -ne $data.orderChecks) {throw 'Incomplete replay'}
    $wall=$data.wallUs.Split(',')
    $cpu=$data.cpuUs.Split(',')
    $alloc=$data.bytes.Split(',')
    if ($wall.Count -ne 7 -or $cpu.Count -ne 7 -or $alloc.Count -ne 7 -or $data.replayWarmups -ne '2'){
        throw 'Missing passes'
    }
    for ($i=0;$i -lt $wall.Count;$i++) {
        [pscustomobject]@{
            version="0.1.$v"; pass=$i+1; warmup=($i -lt 2); keys=[long]$data.replayKeys
            wall_us=[long]$wall[$i]; cpu_us=[long]$cpu[$i]; allocated_bytes=[long]$alloc[$i]
        }
    }
}
New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
$summaries | Set-Content -LiteralPath "$OutputDirectory/wrappers.txt" -Encoding utf8NoBOM
$rows | Export-Csv -LiteralPath "$OutputDirectory/replay.csv" -Encoding utf8NoBOM
$rows
