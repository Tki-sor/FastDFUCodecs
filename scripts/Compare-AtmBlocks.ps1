# Report paired medians within one or more *disjoint* completed world surveys.
# No process is paired to a process from another survey. Select reports from the
# same test setup. Identity checks here cannot detect all configuration changes.
param(
    [Parameter(Mandatory)][string[]]$Report,
    [ValidatePattern('^(none|0[.]1[.][0-9]{1,2})$')][string]$Reference='none',
    [Parameter(Mandatory)][ValidatePattern('^0[.]1[.][0-9]{1,2}$')][string]$Candidate
)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
if($Reference -eq $Candidate -or !$Report.Count){throw 'Select a distinct pair and at least one survey'}

# Two-sided, distribution-free interval for the paired median under independent
# blocks with a common median. Use the largest k whose two tails total at most 5%.
# Ties can make the interval conservative. No interval for fewer than 6 pairs.
function Get-AtmMedianRank([int]$Count) {
    $k=0
    $point=[math]::Pow(0.5,$Count)
    $tail=0.0
    for($i=0;$i -lt [math]::Floor($Count/2);$i++){
        if(2*($tail+$point) -gt 0.05){break}
        $k++
        $tail+=$point
        $point*=($Count-$i)/($i+1)
    }
    return $k
}

function Get-AtmMeasurement($Row,[string]$Metric) {
    $parts=switch($Metric) {
        'menu_to_ready_sum_ms' {'menu_ms','entered_ms'}
        'menu_ready_reload_sum_ms' {'menu_ms','entered_ms','reload_client_ms'}
        default {$Metric}
    }
    [decimal]$total=0
    foreach($part in $parts) {
        $v=$Row.$part
        if(!$v -and $part -eq 'postcheck_heap_bytes'){return $null}
        if($v -cnotmatch '^[0-9]+(?:[.][0-9]+)?$'){throw "Non-numeric $part"}
        $total+=[decimal]::Parse($v,[cultureinfo]::InvariantCulture)
    }
    return $total
}

$seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
$digests=@{}
$layout=$null
$measured=[Collections.Generic.List[object]]::new()
$envKey=$null
foreach($dir in $Report) {
    $path=Join-Path $dir 'trials.csv'
    if(!$seen.Add((Get-FileHash -LiteralPath $path).Hash)){throw 'Duplicate report'}
    $trials=@(Import-Csv -LiteralPath $path)
    $packs=@(Import-Csv -LiteralPath (Join-Path $dir 'packs.csv'))
    if(!$trials.Count -or $packs.Count*2 -ne $trials.Count){throw 'Incomplete world survey'}
    $packKey=$packs[0].sha256_of_sorted_sha256
    if($packKey -cnotmatch '^[A-Fa-f0-9]{64}$' -or @($packs|Where-Object {
        $_.sha256_of_sorted_sha256 -cne $packKey -or $_.top_level_jars -ne $packs[0].top_level_jars
    }).Count){throw 'Pack mismatch'}
    $retained=$trials[0].PSObject.Properties.Name -contains 'postcheck_heap_bytes'
    $arms=@($trials.version|Sort-Object -Unique)
    if($Reference -cnotin $arms -or $Candidate -cnotin $arms){throw 'Pair not in this survey'}
    $groups=@($trials|Group-Object block)
    $shape="$($groups.Count)/$($arms.Count)"
    if($layout -and $layout -cne $shape){throw 'Unequal survey sizes'}
    $layout=$shape
    foreach($group in $groups) {
        if($group.Count -ne 2*$arms.Count -or $group.Name -cnotmatch '^[1-9][0-9]?$'){throw 'Incomplete block'}
        $index=@{}
        foreach($row in $group.Group){
            $key=$row.version+'/'+$row.round
            if($index.ContainsKey($key) -or $row.round -notin '1','2' -or $row.agent_sha256 -cne 'none'){
                throw 'Unexpected trial or optional agent'
            }
            $index[$key]=$row
            foreach($col in 'level_sha256','probe_sha256','java_sha256'){
                if($row.$col -cnotmatch '^[A-Fa-f0-9]{64}$'){throw "Missing $col"}
            }
            $setup=$packKey,$packs[0].top_level_jars,$row.level_sha256,$row.probe_sha256,
                   $row.java_sha256,$row.logical_processors,$retained -join '/'
            if($envKey -and $setup -cne $envKey){throw 'Different environment, template or observer'}
            $envKey=$setup
            if($row.version -ceq 'none'){
                if($row.mod_sha256 -cne 'none'){throw 'Mod in control'}
            }elseif($row.mod_sha256 -cnotmatch '^[A-Fa-f0-9]{64}$'){throw 'Missing mod digest'}
            if($digests.ContainsKey($row.version) -and $digests[$row.version] -cne $row.mod_sha256){
                throw 'Version reused with different binary'
            }
            $digests[$row.version]=$row.mod_sha256
        }
        foreach($arm in $arms) {
            $first=$index[$arm+'/1']
            $second=$index[$arm+'/2']
            if(!$first -or !$second -or $first.cache_before_bytes -ne '0' -or
                $first.cache_after_bytes -ne $second.cache_before_bytes -or
                $first.cache_after_sha256 -cne $second.cache_before_sha256 -or
                [int]$first.position+[int]$second.position -ne $arms.Count+1){
                throw 'Unmatched restarts'
            }
        }
        foreach($round in 1,2){
            $metrics=@('menu_ms','menu_classes','menu_allocated_bytes','menu_peak_rss_bytes')
            if($retained){$metrics+='postcheck_heap_bytes'}
            if($round -eq 2){
                $metrics+='world_present_ms','entered_ms','reload_server_ms','reload_client_ms',
                    'menu_to_ready_sum_ms','menu_ready_reload_sum_ms','entry_allocated_bytes',
                    'reload_allocated_bytes','reload_peak_rss_bytes'
            }
            foreach($metric in $metrics){
                $x=Get-AtmMeasurement $index["$Reference/$round"] $metric
                $y=Get-AtmMeasurement $index["$Candidate/$round"] $metric
                if($null -eq $x -or $null -eq $y){continue}
                $measured.Add([pscustomobject]@{round=$round;metric=$metric;x=$x;y=$y;delta=$x-$y})
            }
        }
    }
}
if($groups.Count*$Report.Count -gt 216){throw 'Too many blocks'}
foreach($g in ($measured|Group-Object round,metric)){
    $data=$g.Group
    $d=@($data.delta|Sort-Object)
    $n=$d.Count
    $rank=Get-AtmMedianRank $n
    $median=($d[[int][math]::Floor(($n-1)/2)]+$d[[int][math]::Floor($n/2)])/2.0
    [pscustomobject]@{
        round=$data[0].round;metric=$data[0].metric
        reference=$Reference;candidate=$Candidate;surveys=$Report.Count;blocks=$groups.Count*$Report.Count
        pairs=$n
        reference_mean=[math]::Round(($data.x|Measure-Object -Average).Average,6)
        candidate_mean=[math]::Round(($data.y|Measure-Object -Average).Average,6)
        mean=[math]::Round(($d|Measure-Object -Average).Average,6)
        median=$median
        lower=@($d|Where-Object {$_ -gt 0}).Count
        higher=@($d|Where-Object {$_ -lt 0}).Count
        tied=@($d|Where-Object {$_ -eq 0}).Count
        rank=$rank
        median_lo=if($rank){$d[$rank-1]}
        median_hi=if($rank){$d[$n-$rank]}
    }
}
