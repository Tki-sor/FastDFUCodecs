# Measure game time inside each fresh JVM, without Gradle startup or profiler overhead.
param(
    [ValidateRange(1,20)][int]$Pairs=10,
    [ValidateRange(0,8192)][int]$Extra=0,
    [string]$RunId=(Get-Date -Format 'yyyyMMdd-HHmmss'),
    [switch]$ReusePrepared
)
$ErrorActionPreference='Stop'
if ($RunId -notmatch '^[A-Za-z0-9_-]+$') { throw 'Invalid series id' }
Push-Location (Join-Path $PSScriptRoot '../game-tests')
try {
    $base='build/1.21.1-neoforge'
    $dest="$base/series/$RunId"
    $mod=Get-Item '../build/libs/fastdfucodecs-0.1.10-experimental+1.21.1-neoforge.jar'
    $sha=(Get-FileHash -LiteralPath $mod.FullName).Hash
    $config="pairs=$Pairs extra=$Extra seed=207136 mod=$sha"
    $csv="$dest/pairs.csv"
    if (Test-Path "$dest/config.txt") {
        if ((Get-Content "$dest/config.txt" -Raw).Trim() -ne $config) { throw 'Cannot mix configurations or artifacts in a series' }
    } else {
        New-Item -ItemType Directory -Path $dest | Out-Null
        $config | Set-Content "$dest/config.txt"
        'trial,order,mode,ready_ms,reload1_ms,reload2_ms,reload3_ms,reload4_ms,reload5_ms,reload6_ms' | Set-Content $csv
    }
    if ($Extra -and !(Test-Path "$dest/extra.zip")) {
        $archive=[IO.Compression.ZipFile]::Open((Join-Path (Get-Location) "$dest/extra.zip"),'Create')
        try {
            function Write-PackEntry([string]$path,[string]$data) {
                $entry=$archive.CreateEntry($path)
                $entry.LastWriteTime=[DateTimeOffset]::new(2000,1,1,0,0,0,[TimeSpan]::Zero)
                $writer=[IO.StreamWriter]::new($entry.Open(),[Text.UTF8Encoding]::new($false))
                try { $writer.Write($data) } finally { $writer.Dispose() }
            }
            Write-PackEntry 'pack.mcmeta' '{"pack":{"pack_format":48,"description":"Extra data for the Fast DFU test"}}'
            for ($index=0; $index -lt $Extra; $index++) {
                $trigger=@('inventory_changed','tick','location','slept_in_bed')[$index%4]
                Write-PackEntry "data/fastdfuextra/advancement/load_$index.json" ('{"criteria":{"entry":{"trigger":"minecraft:'+$trigger+'"}}}')
            }
        } finally { $archive.Dispose() }
    }
    $arguments=@('--console=plain','--max-workers=1','--project-cache-dir',"$base/gradle-cache",'-Pmc=1.21.1','-Ptiming=true','-Preloads=6')
    if ($ReusePrepared) { $arguments+=@('--offline','-x','createMinecraftArtifacts','-x','downloadAssets') }
    for ($trial=0;$trial -lt $Pairs;$trial++) {
        $modes=if ($trial % 2) { 'plan','baseline' } else { 'baseline','plan' }
        $order=0
        foreach ($mode in $modes) {
            $order++
            if (Select-String -LiteralPath $csv -Pattern "^$trial,$order,$mode," -Quiet) { continue }
            if ((Get-FileHash -LiteralPath $mod.FullName).Hash -ne $sha) { throw 'Mod changed during trials' }
            $key="$RunId-$trial-$mode"
            $run="$base/series/$key"
            $log="$dest/$trial-$mode.log"
            if (Test-Path $run) { throw "Existing run directory $run. Use a fresh RunId" }
            New-Item -ItemType Directory -Path $run | Out-Null
            'level-seed=207136' | Set-Content -Encoding ascii "$run/server.properties"
            if ($Extra) {
                New-Item -ItemType Directory -Path "$run/world/datapacks" | Out-Null
                Copy-Item -LiteralPath "$dest/extra.zip" -Destination "$run/world/datapacks/extra.zip"
            }
            Write-Output "Starting $key"
            & '../gradlew.bat' @arguments "-Pprofile=$mode" "-Pseries=$key" runGameTestServer *> $log
            $exitCode=$LASTEXITCODE
            $raw=Get-Content -LiteralPath $log -Raw
            $ready=[regex]::Match($raw,'\[probe\] ready_ms=(\d+)')
            $reloads=[regex]::Matches($raw,'\[probe\] reload=(\d+) ms=([\d.]+)')
            $advancements=[regex]::Matches($raw,('Loaded '+(1400+$Extra)+' advancements\b'))
            if ($exitCode -ne 0 -or !$ready.Success -or $reloads.Count -ne 6 -or $advancements.Count -ne 7 -or
                ([regex]::Matches($raw, 'Loaded 1291 recipes\b')).Count -ne 7 -or
                ($raw.Contains('Fast DFU Codecs 0.1.10-experimental (fastdfucodecs)') -ne ($mode -eq 'plan')) -or
                !$raw.Contains('[probe] checked 384') -or !$raw.Contains('All 1 required tests passed') -or
                $raw -match 'round trips passed|\[fastdfucodecs\] (bypass|transformed|ap4)|Failed to parse|Couldn.t parse') {
                throw "Unexpected game or data pack result. Inspect $log"
            }
            $fields=@($trial,$order,$mode,$ready.Groups[1].Value)
            for ($i=0;$i -lt 6;$i++) {
                if ([int]$reloads[$i].Groups[1].Value -ne ($i+1)) { throw 'Nonsequential reload' }
                $fields+=$reloads[$i].Groups[2].Value
            }
            $fields -join ',' | Tee-Object -FilePath $csv -Append
        }
    }
    & (Join-Path $env:JAVA_HOME 'bin/java.exe') "$PSScriptRoot/PairedStats.java" $csv "$dest/summary.csv"
    if ($LASTEXITCODE -ne 0) { throw 'Statistics failed' }
    Get-Content "$dest/summary.csv"
} finally { Pop-Location }
