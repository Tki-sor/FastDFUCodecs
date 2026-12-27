# Validate menu pairs before exporting anonymous numbers. Run only after all clients exit.
param(
    [Parameter(Mandatory)][string]$Root,
    [ValidateRange(1,32)][int]$Pairs=4,
    [ValidateRange(1,99)][int]$FirstPair=1,
    [string]$OldJar=(Join-Path $PSScriptRoot '../build/libs/fastdfucodecs-0.1.3-experimental+1.21.1-neoforge.jar'),
    [string]$NewJar=(Join-Path $PSScriptRoot '../build/libs/fastdfucodecs-0.1.4-experimental+1.21.1-neoforge.jar'),
    [string]$OutputDirectory=(Join-Path $PSScriptRoot '../docs')
)
$ErrorActionPreference='Stop'
$hash=@{old=(Get-FileHash -LiteralPath $OldJar).Hash;new=(Get-FileHash -LiteralPath $NewJar).Hash}
if($hash.old -eq $hash.new){throw 'Need two different builds'}
$dirs=@()
function Get-StageClock([string[]]$Log,[string]$Pattern) {
    $lines=@($Log -match $Pattern)
    if ($lines.Count -ne 1 -or $lines[0] -notmatch '(\d\d:\d\d:\d\d\.\d{3})\]') {throw "Missing or ambiguous stage $Pattern"}
    [int][TimeSpan]::Parse($Matches[1],[Globalization.CultureInfo]::InvariantCulture).TotalMilliseconds
}
$rows=foreach($pair in 1..$Pairs) {
    foreach($build in 'old','new') {
        $id=$pair+$FirstPair-1
        $dir=(Get-Item -LiteralPath "$Root/$build$id").FullName
        $dirs+=$dir
        $last=0
        foreach($round in 1,2) {
            $trial="$dir/trials/$round"
            $s=Import-Csv -LiteralPath "$trial/summary.csv"
            $log=Get-Content -LiteralPath "$trial/probe.txt"
            $manifest=Get-Content -LiteralPath "$trial/manifest.txt"
            if($manifest -notcontains 'exit_code=0' -or $manifest -notcontains 'record=False menu_only=True reloads=1' -or
                [int]$s.round -ne $round -or $s.mod_sha256 -ne $hash[$build] -or
                $log -notcontains "$($s.menu_ms) menu" -or [int]$s.hooks -ne 8 -or
                [long]$s.cache_before_bytes -ne $last) { throw "Invalid run $build$pair round $round" }
            $last=[long]$s.cache_after_bytes
            $values=[ordered]@{pair=$pair;version=$(if($build -eq 'old'){'0.1.3'}else{'0.1.4'})}
            foreach($key in 'round','start','java','menu_ms','loader_ms','pre_bootstrap_ms','bootstrap_ms','post_bootstrap_ms',
                'probe_constructor_ms','hooks','cache_before_bytes','cache_after_bytes','cache_after_sha256','mod_sha256','probe_sha256'){
                $values[$key]=$s.$key
            }
            # Optional context for large variations outside the voxel loop. Both points are
            # log events from different threads, not a timer for a specific renderer operation.
            $stages=(Select-String -LiteralPath "$trial/latest.log" -Encoding utf8 -SimpleMatch 'Dynamic model bakery initial baking finished','minecraft:textures/atlas/blocks.png-atlas').Line
            $values.model_to_atlas_ms=''
            if($stages.Count -eq 2) {
                $model=Get-StageClock $stages 'Dynamic model bakery initial baking finished'
                $atlas=Get-StageClock $stages 'minecraft:textures/atlas/blocks\.png-atlas'
                $span=($atlas-$model+86400000)%86400000
                if($span -le [int]$s.menu_ms){$values.model_to_atlas_ms=$span}
            }
            $event=@($log -match '^\d+ cache ')
            if($event.Count -ne 1){throw 'Expected a cache observation'}
            foreach($key in 'loaded','stored','disk','memory','misses','diskCells','memoryCells','bytes','readUs'){
                $values[$key]=''
                if($build -eq 'new'){
                    if($event[0] -notmatch " $key=(\d+)\b"){throw "Missing $key in cache counters"}
                    $values[$key]=[long]$Matches[1]
                }
            }
            if($build -eq 'old'){
                if($last -ne 0 -or $event[0] -notmatch ' cache absent$'){throw 'Baseline was not clean'}
            } elseif($last -le 16 -or $last -gt 64MB -or ($round -eq 1 -and ($values.disk -or $values.loaded -or !$values.stored)) -or
                     ($round -eq 2 -and (!$values.disk -or !$values.loaded))) {
                throw "Unexpected cache state in $build$pair round $round"
            }
            if($round -eq 2 -and $build -eq 'new' -and
                (Get-FileHash -LiteralPath "$dir/config/fastdfucodecs/voxel-v1.bin").Hash -ne $s.cache_after_sha256){
                throw 'File changed after second launch'
            }
            [pscustomobject]$values
        }
    }
}
$rows=@($rows|Sort-Object {[DateTimeOffset]$_.start})
if($rows.Count -ne 4*$Pairs -or @($rows.probe_sha256|Sort-Object -Unique).Count -ne 1 -or
    @($rows.java|Sort-Object -Unique).Count -ne 1){throw 'Mismatched builds/probes'}
$out=Join-Path $OutputDirectory 'evidence/0.1.4'
New-Item -Path $out -ItemType Directory -Force|Out-Null
& "$PSScriptRoot/Check-AtmPack.ps1" -GameDir $dirs -Csv "$out/packs.csv"|Out-Null
$rows|Export-Csv -LiteralPath "$out/trials.csv" -Encoding utf8NoBOM
$results=foreach($pair in 1..$Pairs){
    $a=@($rows|Where-Object {$_.pair -eq $pair -and $_.version -eq '0.1.3'})
    $b=@($rows|Where-Object {$_.pair -eq $pair -and $_.version -eq '0.1.4'})
    $cold=[int]$a[0].menu_ms-[int]$b[0].menu_ms
    $warm=[int]$a[1].menu_ms-[int]$b[1].menu_ms
    [pscustomobject]@{pair=$pair; first_saving_ms=$cold; second_saving_ms=$warm; additional_saving_ms=$warm-$cold}
}
$results|Export-Csv -LiteralPath "$out/pairs.csv" -Encoding utf8NoBOM
$template=Get-Content -LiteralPath "$PSScriptRoot/AtmCacheReport.html" -Raw -Encoding utf8
$json=($rows|ConvertTo-Json -AsArray -Depth 3 -Compress).Replace('<','\u003c')
$template.Replace('__CACHE_DATA__',$json)|Set-Content -LiteralPath "$OutputDirectory/voxel-cache.html" -Encoding utf8NoBOM
$results
