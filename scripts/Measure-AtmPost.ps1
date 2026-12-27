# One fresh directory per version, one cache-building pair and six paired restarts.
param(
    [Parameter(Mandatory)][string]$Instance,
    [Parameter(Mandatory)][string]$Root,
    [Parameter(Mandatory)][string]$JavaHome,
    [ValidateRange(2,10)][int]$Rounds=7,
    [switch]$Resume
)
$ErrorActionPreference='Stop'
foreach($version in '0.1.4','0.1.5'){
    $dir=Join-Path $Root $version
    if (Test-Path -LiteralPath $dir) {
        if (!$Resume) {throw "Choose a fresh root for the test directories, found $dir"}
        continue
    }
    & "$PSScriptRoot/Copy-AtmTrial.ps1" -Instance $Instance -Destination $dir -MenuOnly
    & "$PSScriptRoot/Atm-Arguments.ps1" -Instance $Instance -GameDir $dir -OutputFile "$dir/launch.args"
}
foreach($round in 1..$Rounds){
    $versions=if($round%2){'0.1.4','0.1.5'}else{'0.1.5','0.1.4'}
    foreach($version in $versions) {
        $dir=Join-Path $Root $version
        $trial="$dir/trials/$round"
        $mod=Get-Item "$PSScriptRoot/../build/libs/fastdfucodecs-$version-experimental+1.21.1-neoforge.jar"
        if (!$Resume -or !(Test-Path -LiteralPath "$trial/summary.csv")) {
            $s=& "$PSScriptRoot/Run-AtmCache.ps1" -GameDir $dir -ModJar $mod.FullName -JavaHome $JavaHome -Round $round
        }
        $s=Import-Csv -LiteralPath "$trial/summary.csv"
        if ($s.mod_sha256 -cne (Get-FileHash -LiteralPath $mod.FullName).Hash -or [int]$s.hooks -ne 8) {throw 'Version or probe mismatch'}
        "round=$round version=$version menu=$($s.menu_ms) post=$($s.post_bootstrap_ms) ended=$(Get-Date -Format HH:mm:ss)"
    }
}
