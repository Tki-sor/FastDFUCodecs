# Run the plan serially. Each block sees the same save, JDK, probe and launcher settings.
param(
    [Parameter(Mandatory)][string]$Instance,
    [Parameter(Mandatory)][string]$Root,
    [Parameter(Mandatory)][string]$JavaHome,
    [ValidateRange(1,36)][int]$Blocks=4,
    [string]$Save,
    [string]$Template,
    [switch]$Companion,
    [switch]$Prefixes,
    [switch]$NextPair,
    [switch]$NextTrio,
    [ValidateSet('0.1.9','0.1.10')][string]$CandidateVersion='0.1.9',
    [switch]$AfterGc,
    [switch]$MenuOnly,
    [switch]$Resume,
    [switch]$LegacyTrio
)
$ErrorActionPreference='Stop'
if($Prefixes){$Companion=$true}
# Use a never-launched source copy when benchmarking across several hours.
# The original merged version profile is still used to locate loader libraries.
$source=$Instance
if($Template){
    $source=(Get-Item -LiteralPath $Template).FullName
    if(!(Test-Path -LiteralPath "$source/.fastdfu-test") -or
            (Get-Content -LiteralPath "$source/.fastdfu-test") -cne 'fastdfu benchmark' -or
            (Test-Path -LiteralPath "$source/launch.args") -or (Test-Path -LiteralPath "$source/logs") -or
            (Test-Path -LiteralPath "$source/trials") -or (Test-Path -LiteralPath "$source/config/fastdfucodecs/voxel-v1.bin") -or
            (Test-Path -LiteralPath "$source/config/fastdfucodecs/voxel-v2.bin")){
        throw 'Use a fresh Copy-AtmTrial source for -Template'
    }
    $Save='benchmark'
}
$plan=& "$PSScriptRoot/AtmSurveyPlan.ps1" -Root $Root -Blocks $Blocks -Companion:$Companion -MenuOnly:$MenuOnly -LegacyTrio:$LegacyTrio -Prefixes:$Prefixes -NextPair:$NextPair -NextTrio:$NextTrio -CandidateVersion $CandidateVersion
$hash=@{'none'='none'}
$versions=@($plan.version | Where-Object {$_ -notin 'none','opcodes','prefixes'} | Sort-Object -Property {[version]$_} -Unique)
foreach($v in $versions){
    $hash[$v]=(Get-FileHash -LiteralPath "$PSScriptRoot/../build/libs/fastdfucodecs-$v-experimental+1.21.1-neoforge.jar").Hash
}
if($Companion){
    $candidate=$versions[0]
    $hash['opcodes']=$hash[$candidate]
    $agent=(Get-FileHash -LiteralPath "$PSScriptRoot/../build/optional/fastdfu-opcodes-$candidate-experimental.jar").Hash
    if($Prefixes){
        $hash['prefixes']=$hash[$candidate]
        $prefixHash=(Get-FileHash -LiteralPath "$PSScriptRoot/../build/optional/fastdfu-prefixes-0.1.9-experimental.jar").Hash
    }
}
$probeName=if($AfterGc){'aftergc.jar'}else{'observe.jar'}
$probe=(Get-FileHash -LiteralPath "$PSScriptRoot/../build/atm/$probeName").Hash
$java=(Get-FileHash -LiteralPath "$JavaHome/bin/java.exe").Hash
$level=$null
foreach($t in $plan){
    $dir=$t.game
    $trial="$dir/trials/$($t.round)"
    if($t.round -eq 1){
        if(!(Test-Path -LiteralPath $dir)){
            & "$PSScriptRoot/Copy-AtmTrial.ps1" -Instance $source -Destination $dir -Save $Save -MenuOnly:($MenuOnly -or $Companion)
            & "$PSScriptRoot/Atm-Arguments.ps1" -Instance $Instance -GameDir $dir -OutputFile "$dir/launch.args"
        }elseif(!$Resume){throw "Expected fresh directory at $dir"}
        if(!$MenuOnly -and !$Companion -and !(Test-Path -LiteralPath "$trial/complete")){
            $fileHash=(Get-FileHash -LiteralPath "$dir/saves/benchmark/level.dat").Hash
            if($level -and $fileHash -cne $level){throw 'Different save file'}
        }
    }
    if(!$Resume -or !(Test-Path -LiteralPath "$trial/complete")){
        & "$PSScriptRoot/Run-AtmSurvey.ps1" -JavaHome $JavaHome -GameDir $dir -Version $t.version -Round $t.round -World:$t.world -LegacyTrio:$LegacyTrio -AfterGc:$AfterGc
    }
    $manifest=Get-Content -LiteralPath "$trial/manifest.txt"
    if(($manifest -ccontains 'after_gc=True') -ne [bool]$AfterGc){throw 'Changed post-check observer'}
    $agentHash=if($t.version -eq 'opcodes'){$agent}elseif($t.version -eq 'prefixes'){$prefixHash}else{'none'}
    if(!$level){$level=($manifest -cmatch '^level_sha256=') -replace '^level_sha256=','' |Select-Object -First 1}
    foreach($line in 'record=False','verify=False','verify_models=False','exit_code=0',"world=$($t.world)","round=$($t.round)",
        "version=$($t.version)","probe_sha256=$probe","java_sha256=$java","mod_sha256=$($hash[$t.version])",
        "agent_sha256=$agentHash","level_sha256=$level"){
        if($manifest -cnotcontains $line){throw "Expected $line in $trial"}
    }
    if(!(Test-Path -LiteralPath "$trial/complete") -or !(Test-Path -LiteralPath "$trial/latest.log") -or
         !(Test-Path -LiteralPath "$trial/process.csv")){throw 'Missing trial output'}
    $events=Get-Content -LiteralPath "$trial/probe.txt"
    if($AfterGc -and @($events -cmatch '^\d+ retained complete=1 ').Count -ne 1){
        Write-Warning "No verified collection for $trial. Keep timings and flag missing memory evidence."
    }
    if($t.world){
        if(@($events -cmatch '^\d+ inventory ').Count -ne 1 -or ($events -cmatch '^\d+ inventory_error ') -or
                @($events -cmatch '^\d+ recipe_ids count=[1-9]\d*$').Count -ne 1 -or
                !(Test-Path -LiteralPath "$trial/recipe-ids.txt" -PathType Leaf) -or
                !(Get-Item -LiteralPath "$trial/recipe-ids.txt").Length){
            throw "Missing post-reload recipe check in $trial"
        }
        if($AfterGc -and ($manifest -cnotcontains 'crafting_trace=FDJ1' -or
                !(Test-Path -LiteralPath "$trial/crafting-links.fdj" -PathType Leaf) -or
                (Get-Item -LiteralPath "$trial/crafting-links.fdj").Length -lt 4)){
            throw "Missing crafting trace in $trial"
        }
    }
    $menu=($events -cmatch '^\d+ menu$')[0]
    "block=$($t.block) round=$($t.round) position=$($t.position) version=$($t.version) $menu"
}
