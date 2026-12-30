# One combined agent, one mode. Only verify mode compares against the original scans.
param(
    [Parameter(Mandatory)][string]$Trial,
    [switch]$Verify
)
$ErrorActionPreference='Stop'
$mode=if($Verify){'verify'}else{'filter'}
$expected=@(
    '[fastdfu-opcodes] cached opcode names for Mixin 0.16.4+0.8.7'
    "[fastdfu-prefixes] registered mode=$mode"
    "[fastdfu-prefixes] transformed mode=$mode"
    "[fastdfu-targets] registered mode=$mode"
    "[fastdfu-targets] transformed role=reader mode=$mode"
    "[fastdfu-targets] transformed role=writer mode=$mode"
)
$seen=@{}
$groups=@{}
$snapshots=0
[long]$scans=0
[long]$negative=0
[long]$targets=0
[long]$targetNegative=0
[long]$targetFallback=0
$files=@("$Trial/stderr.log","$Trial/console.log")
$markers=Select-String -LiteralPath $files -Pattern '\[fastdfu-(?:prefixes|opcodes|targets)\]'
foreach($marker in $markers){
    $line=$marker.Line.Substring($marker.Matches[0].Index).TrimEnd()
    if($expected -ccontains $line){
        if($seen.ContainsKey($line)){throw 'Duplicate early agent marker'}
        $seen[$line]=$true
    }elseif($line -cmatch '^\[fastdfu-prefixes\] totals configs=([1-9]\d*) scans=(\d+) negative=(\d+) mismatches=0$'){
        $key=$Matches[1]
        if([long]$Matches[3] -gt [long]$Matches[2]){throw 'Inconsistent prefix counters'}
        $groups[$key]=[int]$groups[$key]+1
        $scans+=[long]$Matches[2]
        $negative+=[long]$Matches[3]
        $snapshots++
    }elseif($line -cmatch '^\[fastdfu-targets\] totals configs=([1-9]\d*) checks=(\d+) negative=(\d+) mismatches=0 fallback=(\d+)$'){
        $key=$Matches[1]
        if([long]$Matches[3] -gt [long]$Matches[2]){throw 'Inconsistent target counters'}
        $groups[$key]=[int]$groups[$key]-1
        $targets+=[long]$Matches[2]
        $targetNegative+=[long]$Matches[3]
        $targetFallback+=[long]$Matches[4]
    }else{throw 'Unexpected transformation, mismatch, fallback or incomplete marker'}
}
if($seen.Count -ne $expected.Count){throw 'Missing early agent registration or transformation'}
# Separate hooks can interleave, so pair summaries by configuration count, not line order.
if(!$snapshots -or @($groups.Values | Where-Object {$_ -ne 0}).Count){throw 'Missing or unpaired summary'}
if(!$negative -or !$targetNegative){throw 'No negative observations for one or both guards'}
if($targets -gt $scans){throw 'More target checks than package scans'}
[pscustomobject]@{
    mode=$mode
    snapshots=$snapshots
    scans=$scans
    negatives=$negative
    skipped=if($Verify){0}else{$negative}
    targets=$targets
    targetNegatives=$targetNegative
    targetSkipped=if($Verify){0}else{$targetNegative}
    targetFallback=$targetFallback
}
