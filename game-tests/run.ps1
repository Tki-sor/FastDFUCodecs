param(
    [ValidateSet('1.21.1', '26.1.2', '26.4.1', '26.4')]
    [string[]]$Minecraft = @('1.21.1', '26.1.2', '26.4.1', '26.4'),
    [ValidateSet('baseline', 'disabled', 'merge', 'plan')]
    [string[]]$Profile = @('plan'),
    [switch]$Offline,
    [switch]$ReusePrepared,
    [switch]$RecordEvidence,
    [string]$EvidenceDirectory = (Join-Path $PSScriptRoot 'evidence')
)
$ErrorActionPreference = 'Stop'
$EvidenceDirectory = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($EvidenceDirectory)
Push-Location $PSScriptRoot
try {
    $gradle = Join-Path $PSScriptRoot '../gradlew.bat'
    $java = Join-Path $env:JAVA_HOME 'bin/java.exe'
    $release = '0.1.10-experimental'
    $flags = @('--console=plain', '--max-workers=1')
    if ($Offline) { $flags += '--offline' }
    if ($ReusePrepared) { $flags += @('-x','createMinecraftArtifacts','-x','downloadAssets') }
    if ($RecordEvidence) { New-Item -ItemType Directory -Force -Path $EvidenceDirectory | Out-Null }
    foreach ($mc in $Minecraft) {
        $target = "build/$mc-neoforge"
        $output = "$target/$release"
        $jar = "../build/libs/fastdfucodecs-$release+$mc-neoforge.jar"
        New-Item -ItemType Directory -Force -Path $output | Out-Null
        foreach ($mode in $Profile) {
            Write-Host "Running NeoForge $mc $mode"
            if ($mode -ne 'baseline') { $hash = (Get-FileHash -LiteralPath $jar).Hash }
            $logPath = "$output/$mode.log"
            & $gradle @flags --project-cache-dir "$target/gradle-cache" "-Pmc=$mc" "-Pprofile=$mode" runGameTestServer *> $logPath
            $status = $LASTEXITCODE
            $log = Get-Content -LiteralPath $logPath -Raw
            if ($status -ne 0 -or !$log.Contains('[probe] reload=2') -or !$log.Contains('[probe] checked 384') -or
                    !$log.Contains('[probe] support passed') -or !$log.Contains('[probe] round trips passed') -or
                    !$log.Contains('required tests passed') -or $log.Contains('[fastdfucodecs] bypass')) {
                Get-Content -LiteralPath $logPath -Tail 40
                throw "GameTest failed or never ran. Inspect $logPath"
            }
            if ($mode -ne 'baseline' -and (!$log.Contains("Fast DFU Codecs $release (fastdfucodecs)") -or
                    (Get-FileHash -LiteralPath $jar).Hash -ne $hash)) {
                throw "Unexpected or changed JAR in $logPath"
            }
            if ($mode -eq 'disabled') {
                if ($log -match '\[fastdfucodecs\] (transformed |ap4 .*\b[A-Z_]+=[1-9])' -or
                        !$log.Contains('[probe] profile=disabled enabledProperty=false')) {
                    throw "Disabled mode failed in $logPath"
                }
                $summary = [regex]::Match($log, '(?m)^\[probe\] after reload 2 \[fastdfucodecs\] ap4 [^\r\n]+').Value
                foreach ($counter in 'EXECUTED','MERGED','JSON_READER','JSON_COMPACT','CRI_HIT','CRI_MISS','CRI_SKIP','SUPPORT_GRID','SUPPORT_FALLBACK') {
                    if ($summary -notmatch " $counter=0\b") { throw "Missing disabled $counter in $logPath" }
                }
            }
            $planEvidence = "$EvidenceDirectory/$mc-plan.txt"
            if ($mode -eq 'disabled' -and (Test-Path -LiteralPath $planEvidence)) {
                $plan = Get-Content -LiteralPath $planEvidence -Raw
                $geometry = [regex]::Match($log, '(?m)^\[probe\] support passed [^\r\n]+').Value
                if ($plan.Contains($hash) -and (!$geometry -or !$plan.Contains($geometry))) {
                    throw "Block support differs between enabled and disabled runs in $logPath"
                }
            }
            if ($mode -eq 'plan' -and (!$log.Contains('[probe] profile=plan enabledProperty=null mergeProperty=null planProperty=null thresholdProperty=null') -or
                    !$log.Contains('enabled=true merge=true plan=true threshold=256') -or
                    $log -notmatch '(?m)^\[probe\] before explicit decodes .* EXECUTED=[1-9]')) {
                throw "Missing default plan execution during game loading in $logPath"
            }
            if ($mode -in 'merge','plan') {
                if ($log -notmatch '(?m)^\[probe\] before explicit decodes .* MERGED=[1-9]') {
                    throw "No result merge observed in $logPath"
                }
                foreach ($counter in 'JSON_READER', 'CRI_HIT', 'SUPPORT_GRID') {
                    if ($log -notmatch "(?m)^\[probe\] before explicit decodes .* $counter=[1-9]") {
                        throw "No $counter during game loading in $logPath"
                    }
                }
                $reloadCounters = @('JSON_READER', 'CRI_HIT')
                if ($mc -eq '1.21.1') { $reloadCounters += 'JSON_COMPACT' }
                foreach ($counter in $reloadCounters) {
                    $samples = [regex]::Matches($log, "(?m)^\[probe\] (?:before explicit decodes|after reload [12]) .* $counter=([0-9]+)")
                    if ($samples.Count -ne 3 -or [long]$samples[0].Groups[1].Value -ge [long]$samples[1].Groups[1].Value -or
                            [long]$samples[1].Groups[1].Value -ge [long]$samples[2].Groups[1].Value) {
                        throw "Expected $counter growth during both reloads in $logPath"
                    }
                }
                $providers = @('ClampedNormalFloat', 'ClampedNormalInt', 'Resource', 'SimpleJsonResourceReloadListener',
                    'TagLoader', 'Criterion', 'SupportType$2', 'SupportType$3', 'CubeVoxelShape', 'SliceShape')
                if ($mc -eq '1.21.1') { $providers += @('RegistryDataLoader','BitSetDiscreteVoxelShape','DataFixers') }
                foreach ($provider in $providers) {
                    $pattern = "(?m)^\[fastdfucodecs\] transformed net\.minecraft\.[\w.]+\.$([regex]::Escape($provider))\r?$"
                    if ([regex]::Matches($log, $pattern).Count -ne 1) {
                        throw "Expected a single transform of $provider in $logPath"
                    }
                }
            }
            & $java '-XX:ActiveProcessorCount=2' '-Xmx256m' FlightSummary.java "$output/$mode/server.jfr" |
                Set-Content -Encoding utf8 -LiteralPath "$output/$mode.csv"
            if ($LASTEXITCODE -ne 0) { throw "JFR aggregation failed in $output/$mode" }
            if ($RecordEvidence) {
                $lines = @("Minecraft $mc NeoForge $mode")
                if ($mode -ne 'baseline') { $lines += "$hash $(Split-Path $jar -Leaf)" }
                $lines += Select-String -Path "$output/$mode/classes.log" -Pattern ' (org\.spongepowered\.asm\.launch\.MixinBootstrap|com\.mojang\.serialization\.codecs\.RecordCodecBuilder|dev\.fastdfu\.transform\.Plugin|probe\.NeoProbe) source:' |
                    ForEach-Object { ($_.Line -split ' source:')[0] }
                $lines += Select-String -Path $logPath -Pattern '^\[probe\]|^\[fastdfucodecs\]|required tests passed|^BUILD SUCCESSFUL' | ForEach-Object Line
                $lines | Set-Content -Encoding utf8 -LiteralPath "$EvidenceDirectory/$mc-$mode.txt"
                Copy-Item -LiteralPath "$output/$mode.csv" -Destination "$EvidenceDirectory/$mc-$mode.csv"
            }
        }
    }
} finally {
    Pop-Location
}
