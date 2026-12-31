# Copy only counters and timings. Raw server logs and worlds stay in build/.
param(
    [Parameter(Mandatory)][string]$Ordinary,
    [Parameter(Mandatory)][string]$Expanded
)
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    $mod = Get-Item 'build/libs/fastdfucodecs-0.1.10-experimental+1.21.1-neoforge.jar'
    $digest = (Get-FileHash -LiteralPath $mod.FullName).Hash
    $results = [ordered]@{}
    $out = 'docs/evidence/timing'
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    foreach ($key in 'ordinary','expanded') {
        $id = if ($key -eq 'ordinary') { $Ordinary } else { $Expanded }
        if ($id -notmatch '^[a-zA-Z0-9_-]+$') { throw 'Invalid run id' }
        $base = "game-tests/build/1.21.1-neoforge/series/$id"
        $config = (Get-Content -LiteralPath "$base/config.txt" -Raw).Trim()
        if ($config -notmatch "^pairs=(\d+) extra=(\d+) seed=207136 mod=$digest$") { throw "Mismatched configuration $id" }
        $n = [int]$Matches[1]
        $extra = [int]$Matches[2]
        if (($key -eq 'ordinary') -ne ($extra -eq 0)) { throw 'Incorrect workload' }
        $rows = @(Import-Csv -LiteralPath "$base/pairs.csv")
        if ($rows.Count -ne 2*$n) { throw "Incomplete trial set $id" }
        $pack = if ($extra) { (Get-FileHash -LiteralPath "$base/extra.zip").Hash } else { 'none' }
        foreach ($row in $rows) {
            $test = "$($row.trial)-$($row.mode)"
            $baselineFirst = ([int]$row.trial % 2) -eq 0
            if (([int]$row.order -eq 1) -ne (($row.mode -eq 'baseline') -eq $baselineFirst)) {
                throw "Wrong order for $test"
            }
            if (!(Select-String -LiteralPath "$base-$test/server.properties" -Pattern '^level-seed=207136$' -Quiet)) {
                throw "Unexpected level seed for $test"
            }
            $log = Get-Content -LiteralPath "$base/$test.log" -Raw
            if (!$log.Contains("[probe] ready_ms=$($row.ready_ms)") -or !$log.Contains('BUILD SUCCESSFUL') -or
                !$log.Contains('All 1 required tests passed') -or !$log.Contains('checked 384') -or
                $log.Contains('Fast DFU Codecs 0.1.10-experimental (fastdfucodecs)') -ne ($row.mode -eq 'plan') -or
                [regex]::Matches($log,('Loaded '+(1400+$extra)+' advancements\b')).Count -ne 7 -or
                [regex]::Matches($log,'Loaded 1291 recipes\b').Count -ne 7) { throw "Unverified trial $test" }
            foreach ($i in 1..6) {
                $ms=$row."reload$($i)_ms"
                if (!$log.Contains("[probe] reload=$i ms=$ms")) { throw "Timer mismatch $test $i" }
            }
            if ($extra -and (Get-FileHash -LiteralPath "$base-$test/world/datapacks/extra.zip").Hash -ne $pack) {
                throw "Pack mismatch $test"
            }
        }
        $java = Join-Path $env:JAVA_HOME 'bin/java.exe'
        & $java 'scripts/PairedStats.java' "$base/pairs.csv" "$base/checked-summary.csv"
        if ($LASTEXITCODE -ne 0 -or (Get-FileHash "$base/checked-summary.csv").Hash -ne (Get-FileHash "$base/summary.csv").Hash) {
            throw "Inconsistent paired statistics $id"
        }
        & "$PSScriptRoot/StartupWindows.ps1" -RunId $id -OutputCsv "$out/$key-startup.csv"
        Copy-Item -LiteralPath "$base/pairs.csv" -Destination "$out/$key.csv" -Force
        Copy-Item -LiteralPath "$base/summary.csv" -Destination "$out/$key-summary.csv" -Force
        @($config,"extra_zip_sha256=$pack","checked_jvms=$($rows.Count)","reloads=$($rows.Count*6)") |
            Set-Content -Encoding utf8 "$out/$key.txt"
        $results[$key] = @{ extra=$extra; trials=$rows; stats=@(Import-Csv -LiteralPath "$base/summary.csv") }
    }
    $template = Get-Content "$PSScriptRoot/PairReport.html" -Encoding utf8 -Raw
    $json = ($results | ConvertTo-Json -Depth 6 -Compress).Replace('<','\u003c')
    $template.Replace('__PAIR_DATA__',$json) | Set-Content 'docs/timing.html' -Encoding utf8
} finally { Pop-Location }
