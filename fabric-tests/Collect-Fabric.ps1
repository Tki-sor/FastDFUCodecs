param(
    [ValidateSet('dry','packs','disabled','packs-off')]
    [string[]] $Modes = @('dry','packs','disabled','packs-off'),
    [string] $OutputDirectory = $PSScriptRoot
)
$ErrorActionPreference = 'Stop'
$release = '0.1.10-experimental'
$files = @{
    'dry' = 'evidence.txt'
    'packs' = 'packs-evidence.txt'
    'disabled' = 'disabled-evidence.txt'
    'packs-off' = 'packs-disabled-evidence.txt'
}
$root = "$PSScriptRoot/build/$release"
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
foreach ($mode in $Modes) {
    $proof = foreach ($mc in '1.21.1','26.1.2','26.4.1','26.4') {
        $dir = "$root/$mode-$mc"
        $mod = "fastdfucodecs-$release+$mc-fabric.jar"
        $hash = (Get-FileHash -LiteralPath "$dir/mods/$mod").Hash
        if ((Get-FileHash -LiteralPath "$PSScriptRoot/../build/libs/$mod").Hash -ne $hash) {
            throw "Installed JAR differs from build/libs/$mod"
        }
        $flags = Get-Content "$dir/flags.txt" -Raw
        $lines = Get-Content "$dir/verify.log"
        $off = $mode -in 'disabled','packs-off'
        $disabledFlag = $flags -match '-Dfastdfucodecs\.enabled=false\b'
        if ($off -ne $disabledFlag -or $flags -match '-Dfastdfucodecs\.(threshold|merge|plan|json|criteria|support)=' -or
            (!$off -and $flags -match '-Dfastdfucodecs\.enabled=') -or
            !($lines -match 'Initialized ') -or !(Select-String -LiteralPath "$dir/eula.txt" -Pattern '^eula=false$' -Quiet)) {
            throw "Unexpected launch options or missing initialization for $mode $mc"
        }
        & "$PSScriptRoot/Assert-Fabric.ps1" -Mc $mc -Mode $mode -Log "$dir/verify.log"
        "[$mc] $mod SHA256=$hash"
        "KnotServer --initSettings nogui / $mode-$mc/verify.log"
        "JVM $($flags.Trim())"
        'eula=false'
        if ($mode -in 'packs','packs-off') {
            $pack = (Get-FileHash -LiteralPath "$dir/pack-fixture/placed.zip").Hash
            if ($mode -eq 'packs-off' -and $pack -ne (Get-FileHash -LiteralPath "$root/packs-$mc/pack-fixture/placed.zip").Hash) {
                throw "Different fixture ZIPs for $mc"
            }
            "placed.zip SHA256=$pack"
        }
        $lines | Where-Object {
            $_ -match 'Loading Minecraft |Loading [0-9]+ mods|- fastdfucodecs|\[fastdfucodecs\]|\[fabric-probe\]|\[packs\]|- java (21|25)$|\[main/INFO\]: Initialized |data pack file/placed|Loaded [0-9]+ (advancements|recipes)' -and
                ($_ -notmatch 'fastdfucodecs-stats/INFO.*ap4 ' -or $mode -eq 'disabled')
        } | ForEach-Object { $_ -replace '(Initialized ).+$','$1server.properties, eula.txt' }
        ''
    }
    ($proof -join "`n").TrimEnd() | Set-Content -LiteralPath "$OutputDirectory/$($files[$mode])" -Encoding utf8NoBOM
    Write-Output "Verified four Fabric $mode runs"
}
