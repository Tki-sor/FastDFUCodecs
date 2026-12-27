# Collect only aggregate data. JFR files and raw launch logs can include local environment details.
param([string]$RunId, [int]$Rounds = 5, [string]$LauncherJars)
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    function Get-Median([double[]]$Values) {
        $sorted = @($Values | Sort-Object)
        if (!$sorted.Count) { throw 'Expected at least one sample' }
        return ($sorted[[math]::Floor(($sorted.Count-1)/2)] + $sorted[[math]::Floor($sorted.Count/2)]) / 2.0
    }
    function Get-Number([string]$Text, [string]$Regex) {
        $match = [regex]::Match($Text, $Regex)
        if (!$match.Success) { throw "Missing $Regex" }
        return [double]::Parse($match.Groups[1].Value,[Globalization.CultureInfo]::InvariantCulture)
    }
    function Get-EntryHashes([string]$Path) {
        $zip=[IO.Compression.ZipFile]::OpenRead($Path)
        try {
            $entries=@{}
            foreach ($entry in $zip.Entries) {
                $stream=$entry.Open()
                try { $entries.Add($entry.FullName,(Get-FileHash -Algorithm SHA256 -InputStream $stream).Hash) }
                finally { $stream.Dispose() }
            }
            return $entries
        } finally { $zip.Dispose() }
    }
    $out = 'docs/evidence'
    New-Item -ItemType Directory -Force $out | Out-Null
    $records = foreach ($v in '8.0.16','9.0.19','11.0.22') {
        foreach ($file in (Get-ChildItem "build/results/$v" -File -Filter '*.csv' | Sort-Object Name)) {
            $rows = @(Import-Csv -LiteralPath $file.FullName)
            if ($rows.Count -ne 36 -or ($rows | Where-Object phase -eq measure).Count -ne 20) {
                throw "Incomplete benchmark $file"
            }
            $rows
        }
    }
    if ($records.Count -lt 432) { throw 'Run gradlew benchmark first' }
    $records | Export-Csv -Encoding utf8 "$out/micro.csv"
    $medians = foreach ($group in ($records | Where-Object phase -eq measure | Group-Object dfu,mode,threshold,workload)) {
        $sample = $group.Group
        if ($sample.Count -ne 5) { throw "Unexpected sample count $($group.Name)" }
        [pscustomobject]@{
            dfu=$sample[0].dfu; mode=$sample[0].mode; threshold=$sample[0].threshold; workload=$sample[0].workload
            median_ns_op=Get-Median $sample.ns_per_op
            median_bytes_op=Get-Median $sample.bytes_per_op
            min_ns_op=([double[]]$sample.ns_per_op | Measure-Object -Minimum).Minimum
            max_ns_op=([double[]]$sample.ns_per_op | Measure-Object -Maximum).Maximum
        }
    }
    $medians | Export-Csv -Encoding utf8 "$out/micro-summary.csv"

    $factories = foreach ($v in '8.0.16','9.0.19','11.0.22') {
        foreach ($mode in 'original','plan') {
            $rows = @(Import-Csv -LiteralPath "build/factory-results/$v-$mode.csv")
            if ($rows.Count -ne 18 -or ($rows | Where-Object phase -eq measure).Count -ne 10) {
                throw "Incomplete benchmarkFactories run for $v $mode"
            }
            $rows
        }
    }
    $factories | Export-Csv -Encoding utf8 "$out/factories.csv"

    $jars = Get-ChildItem build/libs -Filter 'fastdfucodecs-*.jar' | Sort-Object Name
    if ($jars.Count -ne 8) { throw 'Expected eight version-specific JARs' }
    $checked = [Collections.Generic.List[object]]::new()
    $jars | ForEach-Object {
        $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $_.FullName).Hash
        $name = $_.Name
        $match = [regex]::Match($name,'\+([0-9.]+)-(neoforge|fabric)\.jar$')
        $proof = if ($match.Groups[2].Value -eq 'fabric') { 'fabric-tests/evidence.txt' } else { "game-tests/evidence/$($match.Groups[1].Value)-plan.txt" }
        $tested = $hash
        $removed = ''
        if ($LauncherJars) {
            $testedFile = Get-Item -LiteralPath (Join-Path $LauncherJars $name)
            $tested = (Get-FileHash -LiteralPath $testedFile.FullName).Hash
            if ($tested -ne $hash) {
                $before=Get-EntryHashes $testedFile.FullName
                $after=Get-EntryHashes $_.FullName
                $removed='previous-compilation-data.bin'
                if (!$before.ContainsKey($removed) -or $after.ContainsKey($removed) -or $after.Count+1 -ne $before.Count) {
                    throw "Unexpected packaging change in $name"
                }
                foreach ($key in $after.Keys) {
                    if ($before[$key] -ne $after[$key]) { throw "Changed launcher entry $name $key" }
                }
            }
        }
        if (!(Select-String -LiteralPath $proof -Pattern $tested -Quiet -SimpleMatch)) { throw "No launcher evidence for $name ($tested)" }
        $checked.Add([pscustomobject]@{file=$name;launcher_sha256=$tested;release_sha256=$hash;removed_entry=$removed})
        "$($hash.ToLowerInvariant())  $name"
    } | Set-Content -Encoding UTF8 "$out/SHA256SUMS"
    $checked | Export-Csv -Encoding utf8 "$out/packaging.csv"
    if (Test-Path 'build/atm10.txt') { Copy-Item 'build/atm10.txt' "$out/atm10-static.txt" }
    if (Test-Path 'build/check.log') {
        $lines = Get-Content build/check.log
        if (!($lines -match 'BUILD SUCCESSFUL') -or ($lines -match '^DFU=').Count -ne 15 -or
            ($lines -match '^Startup passed .* default anchors=1[0-3]$').Count -ne 8 -or
            ($lines -match '^Startup passed .* disabled anchors=0$').Count -ne 8 -or
            ($lines -match '^Boundary checks passed').Count -ne 3) { throw 'Incomplete build/check.log' }
        $lines | Where-Object { $_ -match '^> Task :(diff|boundaries)|^DFU=|^\[fastdfucodecs\] ap4 |^Boundary checks passed|^Verified fastdfucodecs|^Startup passed|^BUILD SUCCESSFUL' } |
            Set-Content -Encoding UTF8 "$out/differential.txt"
    }
    if (!$RunId) { return }
    if ($RunId -notmatch '^[A-Za-z0-9_-]+$') { throw 'Invalid run id' }
    $series = 'game-tests/build/1.21.1-neoforge/series'
    $recordings = foreach ($i in 0..($Rounds-1)) {
        foreach ($mode in 'baseline','merge','plan') {
            "$series/$RunId-$i-$mode/server.jfr"
        }
    }
    $timeCsv = & (Join-Path $env:JAVA_HOME 'bin/java.exe') '-XX:ActiveProcessorCount=1' -Xmx192m scripts/PhaseTimes.java @recordings
    if ($LASTEXITCODE -ne 0) { throw 'Cannot read phase timestamps' }
    $times = @{}
    $timeCsv | ConvertFrom-Csv | ForEach-Object { $times[$_.key] = $_ }
    $all = foreach ($i in 0..($Rounds-1)) {
        foreach ($mode in 'baseline','merge','plan') {
            $csv = "$series/$RunId/$i-$mode.csv"
            $body = Get-Content -LiteralPath $csv -Raw
            $before = [regex]::Match($body,'before explicit decodes [^\r\n]+').Value
            $final = [regex]::Match($body,'(?m)^# \[fastdfucodecs\] ap4 [^\r\n]+').Value
            $time = $times["$RunId-$i-$mode"]
            if (!$time -or $time.server_to_probe_ms -eq '-1') { throw "Missing phase $i $mode" }
            if ($mode -ne 'baseline' -and (!$before -or !$final)) { throw "Missing counters $i $mode" }
            $log = Get-Content -LiteralPath "$series/$RunId/$i-$mode.log" -Raw
            if ($log -notmatch 'All 1 required tests passed' -or $log -notmatch 'BUILD SUCCESSFUL') { throw "Failed game trial $i $mode" }
            [pscustomobject]@{
                trial=$i; mode=$mode
                jvm_wall_ms=$time.jvm_wall_ms
                server_thread_ms=$time.server_thread_ms
                probe_enter_ms=$time.probe_enter_ms
                server_to_probe_ms=$time.server_to_probe_ms
                jfr_observation_ms=Get-Number $body 'observation_ms=(\d+)'
                reload1_ms=Get-Number $body 'reload=1 ms=([\d.]+)'
                reload2_ms=Get-Number $body 'reload=2 ms=([\d.]+)'
                gc_pause_ms=(Get-Number $body 'gc_pause_ns=(\d+)') / 1e6
                allocation_weight_B=Get-Number $body '(?m)^total,\d+,(\d+),'
                peak_observed_metaspace_B=Get-Number $body 'peak_observed_metaspace_B=(\d+)'
                class_load_events=Get-Number $body 'class_load_events=(\d+)'
                class_unload_events=Get-Number $body 'class_unload_events=(\d+)'
                linked=if ($final) { Get-Number $final ' LINKED=(\d+)' } else { 0 }
                link_ms=if ($final) { (Get-Number $final ' LINK_NANOS=(\d+)') / 1e6 } else { 0 }
                early_plans=if ($before) { Get-Number $before ' EXECUTED=(\d+)' } else { 0 }
                early_merges=if ($before) { Get-Number $before ' MERGED=(\d+)' } else { 0 }
                total_plans=if ($final) { Get-Number $final ' EXECUTED=(\d+)' } else { 0 }
                total_merges=if ($final) { Get-Number $final ' MERGED=(\d+)' } else { 0 }
                budget=if ($final) { Get-Number $final ' BUDGET=(\d+)' } else { 0 }
            }
        }
    }
    $all | Export-Csv -Encoding utf8 "$out/game.csv"
    $summary = foreach ($mode in 'baseline','merge','plan') {
        $values = $all | Where-Object mode -eq $mode
        foreach ($column in ($all[0].psobject.Properties.Name | Select-Object -Skip 2)) {
            $data = [double[]]$values.$column
            [pscustomobject]@{mode=$mode;metric=$column;median=Get-Median $data
                min=($data | Measure-Object -Minimum).Minimum;max=($data | Measure-Object -Maximum).Maximum}
        }
    }
    $summary | Export-Csv -Encoding utf8 "$out/game-summary.csv"
    $summary | Where-Object metric -in 'jvm_wall_ms','probe_enter_ms','reload1_ms','reload2_ms','allocation_weight_B' |
        Format-Table
} finally {
    Pop-Location
}
