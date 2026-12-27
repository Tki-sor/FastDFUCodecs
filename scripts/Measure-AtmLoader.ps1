# Independent version directories per pair. Counterbalance cold and next-process order.
param(
    [Parameter(Mandatory)][string]$Instance,
    [Parameter(Mandatory)][string]$Root,
    [Parameter(Mandatory)][string]$JavaHome,
    [ValidateRange(1,16)][int]$Pairs=6,
    [switch]$Resume
)
$ErrorActionPreference='Stop'
$mods=@{}
foreach($version in '0.1.5','0.1.6'){
    $mods[$version]=Get-Item -LiteralPath "$PSScriptRoot/../build/libs/fastdfucodecs-$version-experimental+1.21.1-neoforge.jar"
    foreach($pair in 1..$Pairs){
        $dir=Join-Path $Root "$pair-$version"
        if(Test-Path -LiteralPath $dir){
            if(!$Resume){throw "Select a fresh test directory. Found $dir"}
            continue
        }
        & "$PSScriptRoot/Copy-AtmTrial.ps1" -Instance $Instance -Destination $dir -MenuOnly
        & "$PSScriptRoot/Atm-Arguments.ps1" -Instance $Instance -GameDir $dir -OutputFile "$dir/launch.args"
    }
}
foreach($pair in 1..$Pairs){
    foreach($round in 1,2){
        $versions=if(($pair+$round)%2 -eq 0){'0.1.5','0.1.6'}else{'0.1.6','0.1.5'}
        foreach($version in $versions){
            $dir=Join-Path $Root "$pair-$version"
            $trial="$dir/trials/$round"
            $jar=$mods[$version].FullName
            if(!$Resume -or !(Test-Path -LiteralPath "$trial/summary.csv")){
                $s=& "$PSScriptRoot/Run-AtmCache.ps1" -GameDir $dir -ModJar $jar -JavaHome $JavaHome -Round $round -ModelInventory
            }
            $s=Import-Csv -LiteralPath "$trial/summary.csv"
            if ($s.mod_sha256 -cne (Get-FileHash -LiteralPath $jar).Hash -or [int]$s.hooks -ne 8){throw 'Missing mod or hooks'}
            "pair=$pair round=$round version=$version menu=$($s.menu_ms) post=$($s.post_bootstrap_ms) ended=$(Get-Date -Format HH:mm:ss)"
        }
    }
}
