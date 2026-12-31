# Export sanitized per-JVM rows, point-in-time snapshots and phase differences.
# Preserve unrounded measurements in bytes and milliseconds. The process peak
# at a marker is the last Windows high-water mark sampled up to that timestamp.
param(
    [Parameter(Mandatory)][string]$Root,
    [Parameter(Mandatory)][string]$Output,
    [ValidateRange(1,36)][int]$Blocks=4,
    [switch]$Companion,
    [switch]$Prefixes,
    [switch]$NextPair,
    [switch]$NextTrio,
    [ValidateSet('0.1.9','0.1.10')][string]$CandidateVersion='0.1.9',
    [switch]$MenuOnly,
    [switch]$Partial,
    [switch]$LegacyTrio
)
$ErrorActionPreference='Stop'
if($Prefixes){$Companion=$true}
$plan=& "$PSScriptRoot/AtmSurveyPlan.ps1" -Root $Root -Blocks $Blocks -Companion:$Companion -MenuOnly:$MenuOnly -LegacyTrio:$LegacyTrio -Prefixes:$Prefixes -NextPair:$NextPair -NextTrio:$NextTrio -CandidateVersion $CandidateVersion
$target=(New-Item -ItemType Directory -Force -Path $Output).FullName
function Read-AtmSurveyValues([string]$Line){
    $v=@{}
    foreach($token in $Line.Split(' ')){
        if($token -cmatch '^([a-zA-Z][a-zA-Z0-9_]*)=([a-zA-Z0-9_.+-]+)$'){
            if($v.ContainsKey($Matches[1])){throw "Duplicate $($Matches[1])"}
            $v[$Matches[1]]=$Matches[2]
        }
    }
    $v
}
function Get-AtmSurveyKeys([string]$Name) {
    $matchesForKey=@($events -cmatch "^\d+ $Name ")
    if($matchesForKey.Count -ne 1){throw "Missing or duplicate $Name in $trial"}
    $values=Read-AtmSurveyValues $matchesForKey[0]
    if(!$values.psbase.Count){throw "Missing $Name values"}
    $values
}
function Get-AtmSurveyRow([string]$Name){
    $values=Get-AtmSurveyKeys $Name
    $out=[ordered]@{}+$id
    # The inventory probe has a field named "keys". Access the actual
    # Hashtable properties even if the input includes keys, values or count.
    foreach($key in ($values.psbase.Keys|Sort-Object)){
        if($out.Contains($key)){throw "Reserved identity key $key"}
        $out[$key]=$values[$key]
    }
    [pscustomobject]$out
}
function Get-AtmSurveySnapshot([string]$Name){
    $values=Get-AtmSurveyKeys "metrics $Name"
    $stamp=[long]$values.epoch
    if($stamp -le 0){throw 'Invalid event time'}
    $p=$samples[0]
    foreach($s in $samples){
        if([long]$s.epoch -gt $stamp){break}
        $p=$s
    }
    $out=[ordered]@{}+$id
    $out.phase=$Name
    foreach($key in 'used','committed','nonheap','allocated','gc','gcms','cpuNs','classes'){
        if(!$values.ContainsKey($key) -or [long]$values[$key] -lt 0){throw "Invalid $key metric"}
        $out[$key]=[long]$values[$key]
    }
    foreach($key in 'metaspace','lastGcHeap','lastGcAge'){
        $out[$key]=$null
        if($values.ContainsKey($key) -and [long]$values[$key] -ge 0){$out[$key]=[long]$values[$key]}
    }
    $out.rss=[long]$p.rss
    $out.peak_rss=[long]$p.peak
    $out.private_bytes=[long]$p.private
    $out.sample_lag_ms=$stamp-[long]$p.epoch
    if($out.rss -le 0 -or $out.peak_rss -lt $out.rss -or $out.sample_lag_ms -lt 0){throw 'Invalid process sample'}
    $snapshots.Add([pscustomobject]$out)
    [pscustomobject]@{jvm=$out; system=$p; epoch=$stamp}
}
function Add-AtmSurveyPhase([string]$Name,$Start,$End){
    $a=if($Start){$Start.system}else{$samples[0]}
    $b=$End.system
    $total=[long]$b.user-[long]$a.user+[long]$b.kernel-[long]$a.kernel
    $idle=[long]$b.idle-[long]$a.idle
    if($total -le 0 -or $idle -lt 0 -or $idle -gt $total){throw 'Invalid GetSystemTimes interval'}
    $row[$Name+'_system_busy_pct']=[math]::Round(100.0*($total-$idle)/$total,3)
    # This is an estimate: Windows CPU and wall-clock samples are separate calls.
    $own=([long]$b.cpu_ms-[long]$a.cpu_ms)*10000.0
    $row[$Name+'_other_busy_pct']=[math]::Round(100.0*($total-$idle-$own)/$total,3)
    $diff=@{}
    foreach($field in 'gc','gcms','allocated','cpuNs','classes'){
        $value=$End.jvm[$field]
        if($Start){$value-=$Start.jvm[$field]}
        if($value -lt 0){throw "Counter decreased for $field"}
        $diff[$field]=$value
    }
    $row[$Name+'_cpu_ms']=[math]::Round($diff.cpuNs/1000000.0,3)
    $row[$Name+'_allocated_bytes']=$diff.allocated
    $row[$Name+'_gc_count']=$diff.gc
    $row[$Name+'_gc_ms']=$diff.gcms
    $row[$Name+'_classes']=$diff.classes
    $row[$Name+'_heap_bytes']=$End.jvm.used
    $row[$Name+'_committed_bytes']=$End.jvm.committed
    $row[$Name+'_nonheap_bytes']=$End.jvm.nonheap
    $row[$Name+'_metaspace_bytes']=$End.jvm.metaspace
    $row[$Name+'_last_gc_heap_bytes']=$End.jvm.lastGcHeap
    $row[$Name+'_last_gc_age_ms']=$End.jvm.lastGcAge
    $row[$Name+'_private_bytes']=$End.jvm.private_bytes
    $row[$Name+'_rss_bytes']=$End.jvm.rss
    $row[$Name+'_peak_rss_bytes']=$End.jvm.peak_rss
}
# Align the menu log clock to its epoch snapshot, including launches across
# midnight. The published rows contain durations and sample offsets only.
function Find-AtmSurveySample([long]$TimeMs){
    $low=0
    $high=$samples.Count-1
    while($low -lt $high){
        $mid=($low+$high) -shr 1
        if([long]$samples[$mid].epoch -lt $TimeMs){$low=$mid+1}else{$high=$mid}
    }
    if($low -gt 0 -and $TimeMs-[long]$samples[$low-1].epoch -lt [long]$samples[$low].epoch-$TimeMs){$low--}
    $samples[$low]
}
function Add-AtmStartupWindows([long]$Epoch,[long]$ClockMs){
    $offset=[long]([DateTimeOffset]::Parse($m.start)).Offset.TotalMilliseconds
    $local=($Epoch+$offset)%86400000
    $shift=($ClockMs-$local+129600000)%86400000-43200000
    if([math]::Abs($shift) -gt 60000){throw 'Menu clock is inconsistent with epoch samples'}
    $end=$Epoch+$shift
    $wall=[long]$row.menu_ms
    $parts='loader','pre_bootstrap','bootstrap','boot_to_neo','neo_to_sync','sync_to_client','client_to_reload',
        'reload_to_models','models_to_bake','bake_to_blocks','blocks_to_particles','particles_to_title','title_to_done','done_to_menu'
    $spans=[ordered]@{jvm_to_launcher=$wall}
    foreach($name in $parts){
        $spans[$name]=[long]$row[$name+'_ms']
        $spans.jvm_to_launcher-=$spans[$name]
    }
    $start=$end-$wall
    $a=Find-AtmSurveySample $start
    foreach($item in $spans.GetEnumerator()){
        $duration=$item.Value
        $stop=$start+$duration
        $b=Find-AtmSurveySample $stop
        $w=[ordered]@{}+$id
        $w.window=$item.Key
        $w.wall_ms=$duration
        $w.sample_ms=[long]$b.epoch-[long]$a.epoch
        $w.begin_error_ms=[long]$a.epoch-$start
        $w.end_error_ms=[long]$b.epoch-$stop
        $w.cpu_ms=$null
        $w.rss_change_bytes=$null
        $w.system_busy_pct=$null
        $w.other_busy_pct=$null
        $total=[long]$b.user-[long]$a.user+[long]$b.kernel-[long]$a.kernel
        if($w.sample_ms -gt 0 -and $total -gt 0){
            $w.cpu_ms=[long]$b.cpu_ms-[long]$a.cpu_ms
            $w.rss_change_bytes=[long]$b.rss-[long]$a.rss
            $busy=$total-([long]$b.idle-[long]$a.idle)
            $w.system_busy_pct=[math]::Round(100.0*$busy/$total,3)
            $w.other_busy_pct=[math]::Round(100.0*($busy-$w.cpu_ms*10000.0)/$total,3)
        }
        $windows.Add([pscustomobject]$w)
        $start=$stop
        $a=$b
    }
    if($start -ne $end){throw 'Incorrect startup time partition'}
}
$windows=[Collections.Generic.List[object]]::new()
$models=[Collections.Generic.List[object]]::new()
$recipes=[Collections.Generic.List[object]]::new()
$snapshots=[Collections.Generic.List[object]]::new()
$rows=@(foreach($t in $plan){
    $trial="$($t.game)/trials/$($t.round)"
    if(!(Test-Path -LiteralPath "$trial/complete")){
        if($Partial){continue}
        throw "Missing $trial"
    }
    $m=ConvertFrom-StringData -StringData (Get-Content -LiteralPath "$trial/manifest.txt" -Raw)
    if($m.version -cne $t.version -or $m.round -ne $t.round -or $m.world -ne [string]$t.world -or
        $m.record -ne 'False' -or $m.verify -ne 'False' -or $m.exit_code -ne '0'){throw "Different settings $trial"}
    $id=[ordered]@{block=$t.block;round=$t.round;position=$t.position;version=$t.version}
    $row=[ordered]@{}+$id
    foreach($key in 'java','java_sha256','mod_sha256','agent_sha256','probe_sha256','level_sha256',
        'logical_processors','cache_before_bytes','cache_after_bytes','cache_after_sha256'){
        if(!$m.ContainsKey($key)){throw "Missing $key"}
        $row[$key]=$m[$key]
    }
    $row.cache_before_sha256=$m.cache_before_sha256
    $events=Get-Content -LiteralPath "$trial/probe.txt" -Encoding utf8
    $times=& "$PSScriptRoot/Read-AtmTrial.ps1" -GameDir $t.game -SurveyRound $t.round
    $stages=& "$PSScriptRoot/Atm-PostStages.ps1" -Log "$trial/latest.log" -UntilMenu -IncludeClock
    if([int]$times.post_bootstrap_ms -ne [int]$stages.post_bootstrap_ms){throw 'Post-bootstrap mismatch'}
    foreach($x in $times,$stages){
        foreach($field in $x.PSObject.Properties){
            if($field.Name -in 'trial','record','mode','hook_names','menu_local_ms'){continue}
            $row[$field.Name]=$field.Value
        }
    }
    if($t.version -eq 'none'){
        if($row.hooks -or [long]$m.cache_after_bytes -or $m.mod_sha256 -ne 'none'){throw 'Unexpected mod in baseline'}
    }elseif(!$row.hooks -or $m.mod_sha256 -eq 'none'){throw 'No hooks'}
    foreach($key in 'loaded','stored','disk','memory','misses','diskCells','memoryCells','readUs'){
        $row['voxel_'+$key]=$null
    }
    if($t.version -ne 'none'){
        $cache=Get-AtmSurveyKeys cache
        foreach($key in $cache.psbase.Keys){
            if($row.Contains('voxel_'+$key)){$row['voxel_'+$key]=$cache[$key]}
        }
        if($t.round -eq 2 -and ([int]$cache.loaded -le 0 -or [int]$cache.disk -le 0)){throw "Unused disk cache in $trial"}
        if($t.round -eq 1 -and ([int]$cache.loaded -or [int]$cache.disk)){throw 'Unexpected pre-existing cache'}
    }
    $samples=Import-Csv -LiteralPath "$trial/process.csv"
    if($samples.Count -lt 2){throw "Missing system samples $trial"}
    $menu=Get-AtmSurveySnapshot menu
    Add-AtmSurveyPhase menu $null $menu
    if($m.start){Add-AtmStartupWindows $menu.epoch $stages.menu_local_ms}
    foreach($phase in 'entry','reload'){
        foreach($key in 'system_busy_pct','other_busy_pct','cpu_ms','allocated_bytes','gc_count','gc_ms',
            'classes','heap_bytes','committed_bytes','nonheap_bytes','metaspace_bytes','last_gc_heap_bytes',
            'last_gc_age_ms','private_bytes','rss_bytes','peak_rss_bytes'){$row[$phase+'_'+$key]=$null}
    }
    if($t.world){
        $open=Get-AtmSurveySnapshot open
        $ready=Get-AtmSurveySnapshot ready
        $request=Get-AtmSurveySnapshot reload_request
        $reloaded=Get-AtmSurveySnapshot reload_client
        $done=Get-AtmSurveySnapshot done
        Add-AtmSurveyPhase entry $open $ready
        Add-AtmSurveyPhase reload $request $reloaded
        $recipes.Add((Get-AtmSurveyRow inventory))
    }else{
        $models.Add((Get-AtmSurveyRow model))
    }
    if($m.after_gc -ceq 'True'){
        $check=Get-AtmSurveyKeys retained
        $last=@($events -cmatch '^\d+ (model |inventory |retained )')
        if($last.Count -ne 2 -or $last[-1] -cnotmatch '^(\d+) retained '){throw 'Expected post-check collection after inventory'}
        $stamp=[long]$Matches[1]
        $prior=[long]$last[0].Split(' ')[0]
        foreach($column in 'heap_bytes','committed_bytes','nonheap_bytes','metaspace_bytes','classes','gc_ms'){
            $row["postcheck_$column"]=$null
        }
        if($check.complete -ceq '1'){
            if([long]$check.end -gt $stamp+2 -or ([long]$check.end-[long]$check.pause) -lt $prior-2 -or
                    [long]$check.pause -lt 0 -or [long]$check.classes -le 0 -or
                    [long]$check.heap -le 0 -or [long]$check.committed -lt [long]$check.heap -or
                    [long]$check.metaspace -le 0 -or [long]$check.nonheap -lt [long]$check.metaspace){
                throw 'Invalid post-check collection'
            }
            foreach($key in 'heap','committed','nonheap','metaspace'){$row["postcheck_${key}_bytes"]=[long]$check[$key]}
            $row.postcheck_classes=[long]$check.classes
            $row.postcheck_gc_ms=[long]$check.pause
        }elseif($check.complete -cne '0'){throw 'Invalid post-check result'}
    }
    [pscustomobject]$row
})
if(!$rows){throw 'No completed trials'}
foreach($key in 'java_sha256','probe_sha256','logical_processors','level_sha256'){
    if(@($rows.$key|Sort-Object -Unique).Count -ne 1){throw "Mixed $key"}
}
foreach($g in ($rows|Group-Object version)){
    if(@($g.Group.mod_sha256|Sort-Object -Unique).Count -ne 1 -or
        @($g.Group.agent_sha256|Sort-Object -Unique).Count -ne 1){throw 'Mixed versions'}
}
$rows|Export-Csv -LiteralPath "$target/trials.csv" -Encoding utf8NoBOM
$snapshots|Export-Csv -LiteralPath "$target/metrics.csv" -Encoding utf8NoBOM
if($windows.Count){$windows|Export-Csv -LiteralPath "$target/startup-windows.csv" -Encoding utf8NoBOM}
if($models.Count){$models|Export-Csv -LiteralPath "$target/models.csv" -Encoding utf8NoBOM}
if($recipes.Count){$recipes|Export-Csv -LiteralPath "$target/recipes.csv" -Encoding utf8NoBOM}
$rows|Select-Object block,round,position,version,menu_ms,dfu_ms,dfu_tail_ms,entered_ms,reload_client_ms,menu_other_busy_pct
