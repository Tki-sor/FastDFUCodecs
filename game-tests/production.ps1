param(
    [Parameter(Mandatory)][string]$Java21,
    [Parameter(Mandatory)][string]$Java25,
    [ValidateSet('1.21.1', '26.1.2', '26.4.1', '26.4')]
    [string[]]$Minecraft = @('1.21.1', '26.1.2', '26.4.1', '26.4'),
    [switch]$RecordEvidence
)
$ErrorActionPreference = 'Stop'
$versions = @{'1.21.1'='21.1.238'; '26.1.2'='26.1.2.71'; '26.4.1'='26.4.1.0-beta'; '26.4'='26.4.0.31-beta'}
$release = '0.1.10-experimental'
if ($RecordEvidence) { New-Item -ItemType Directory -Force -Path "$PSScriptRoot/evidence" | Out-Null }
foreach ($mc in $Minecraft) {
    $neo = $versions[$mc]
    $dir = Join-Path $PSScriptRoot "build/prod-$neo"
    $server = Join-Path $dir 'server'
    $name = "fastdfucodecs-$release+$mc-neoforge.jar"
    $source = Join-Path $PSScriptRoot "../build/libs/$name"
    $java = Join-Path $(if ($mc -eq '1.21.1') { $Java21 } else { $Java25 }) 'bin/java.exe'
    $hash = (Get-FileHash -LiteralPath $source).Hash
    Push-Location $server
    try {
        if ((Test-Path world) -or ((Test-Path eula.txt) -and !(Select-String -LiteralPath eula.txt -Pattern '^eula=false$' -Quiet))) {
            throw 'Expected an isolated server with no world and no accepted EULA'
        }
        New-Item -ItemType Directory -Force -Path mods | Out-Null
        if (Get-ChildItem -LiteralPath mods -Force | Where-Object { $_.Name -ne $name }) {
            throw 'Unexpected additional files in the test mods directory'
        }
        Copy-Item -LiteralPath $source -Destination mods
        $report = @("NeoForge $neo installer SHA256 $((Get-FileHash ../installer.jar).Hash)", "$hash $name")
        $logFile = "../initSettings-$release.log"
        $winArgs = "libraries/net/neoforged/neoforge/$neo/win_args.txt"
        & $java '-XX:ActiveProcessorCount=1' '-Xmx768m' '-Dfastdfucodecs.diagnostics=true' "@$winArgs" --initSettings nogui *> $logFile
        $status = $LASTEXITCODE
        $log = Get-Content -LiteralPath $logFile -Raw
        $cancelled = $mc -ne '1.21.1' -and $status -eq 1 -and
            $log.Contains("FatalStartupException: Couldn't find Minecraft server thread") -and
            $log.IndexOf('Closing FML Loader') -gt $log.IndexOf('You need to agree to the EULA')
        if (!$log.Contains("Fast DFU Codecs $release (fastdfucodecs)") -or !$log.Contains('[fastdfucodecs] adapter=game') -or
                ($status -ne 0 -and !$cancelled) -or $log.Contains('[fastdfucodecs] bypass') -or
                !$log.Contains('You need to agree to the EULA') -or (Test-Path world) -or
                !(Select-String -LiteralPath eula.txt -Pattern '^eula=false$' -Quiet)) {
            Get-Content $logFile -Tail 24
            throw "Missing production loader evidence for $mc"
        }
        $report += "No enabled/threshold override, --initSettings exit=$status"
        $report += Select-String -LiteralPath $logFile -Pattern 'Fast DFU Codecs|Minecraft [0-9]|NeoForge [0-9]|Launching target|^\[fastdfucodecs\]|need to agree|Starting FancyModLoader|CancellationException|FatalStartupException|Closing FML Loader' |
            ForEach-Object Line
        $report += 'eula=false', 'worldExists=false'
        $asm = switch ($mc) {
            '1.21.1' { '9.8' }
            '26.1.2' { '9.9.1' }
            default { '9.11' }
        }
        $cp = @("mods/$name")
        foreach ($library in 'asm', 'asm-tree') {
            $cp += "libraries/org/ow2/asm/$library/$asm/$library-$asm.jar"
        }
        $game = if ($mc -eq '1.21.1') {
            'libraries/net/minecraft/server/1.21.1-20240808.144430/server-1.21.1-20240808.144430-srg.jar'
        } else {
            "libraries/net/neoforged/minecraft-server-patched/$neo/minecraft-server-patched-$neo.jar"
        }
        foreach ($check in 'GameTargets', 'Criterion', 'Json') {
            $report += & $java '-XX:ActiveProcessorCount=1' '-Xmx128m' '-Dfastdfucodecs.diagnostics=true' -cp ($cp -join ';') "../../../../scripts/Check-$check.java" $game
            if ($LASTEXITCODE -ne 0 -or $hash -ne (Get-FileHash -LiteralPath "mods/$name").Hash) {
                throw "Static verification failed for $mc ($check)"
            }
        }
        if ($RecordEvidence) {
            $report | Set-Content -Encoding utf8 -LiteralPath "$PSScriptRoot/evidence/$mc-production.txt"
        }
        $report
    } finally {
        Pop-Location
    }
}
