# No game, network, or files needed. Validate complete cycles and the resume prefix.
$ErrorActionPreference='Stop'
$cases=@(
    @{names='none,0.1.6,0.1.7,0.1.8';blocks=4;settings=@{}},
    @{names='none,0.1.6,0.1.7';blocks=6;settings=@{LegacyTrio=$true}},
    @{names='0.1.7,opcodes';blocks=2;settings=@{LegacyTrio=$true;Companion=$true}},
    @{names='0.1.8,opcodes';blocks=2;settings=@{Companion=$true}},
    @{names='0.1.8,opcodes,prefixes';blocks=6;settings=@{Prefixes=$true}},
    @{names='0.1.8,0.1.9';blocks=2;settings=@{NextPair=$true}},
    @{names='none,0.1.8,0.1.9';blocks=6;settings=@{NextTrio=$true}},
    @{names='0.1.9,0.1.10';blocks=2;settings=@{NextPair=$true;CandidateVersion='0.1.10'}},
    @{names='none,0.1.9,0.1.10';blocks=6;settings=@{NextTrio=$true;CandidateVersion='0.1.10'}}
)
$planScript=Join-Path $PSScriptRoot 'AtmSurveyPlan.ps1'
foreach($case in $cases){
    $settings=$case.settings
    $names=$case.names.Split(',')
    $n=$names.Length
    $cycles=$case.blocks
    $early=$names -contains 'opcodes'
    $first=@(& $planScript -Root $PSScriptRoot -Blocks $cycles @settings)
    $twice=@(& $planScript -Root $PSScriptRoot -Blocks (2*$cycles) @settings)
    if($first.Count -ne 2*$cycles*$n -or $twice.Count -ne 2*$first.Count){throw 'Plan length'}
    $positions=@{}
    $neighbours=@{}
    for($i=0;$i -lt $first.Count;$i++){
        $row=$first[$i]
        $same=$twice[$i]
        $other=$twice[$first.Count+$i]
        $b=1+[int][Math]::Floor($i/(2*$n))
        $r=1+[int][Math]::Floor(($i%(2*$n))/$n)
        $pos=1+$i%$n
        if($row.version -notin $names -or $row.position -ne $pos -or $row.block -ne $b -or $row.round -ne $r -or
           $row.world -ne ($r -eq 2 -and !$early) -or ($same|ConvertTo-Json -Compress) -cne ($row|ConvertTo-Json -Compress) -or
           $other.version -cne $row.version -or $other.game -eq $row.game){throw 'Wrong order, world, or resume prefix'}
        if($r -eq 2){
            $mirror=$first[$i-2*$pos+1]
            if($row.game -cne $mirror.game -or $row.version -cne $mirror.version){throw 'Round is not reversed'}
        }else{
            $positions["$pos/$($row.version)"]++
            if($pos -gt 1){$neighbours["$($first[$i-1].version)/$($row.version)"]++}
        }
    }
    if(@($first.game | Sort-Object -Unique).Count -ne $cycles*$n -or $positions.Count -ne $n*$n -or
       $neighbours.Count -ne $n*($n-1) -or @((@($positions.Values)+@($neighbours.Values))|Where-Object {$_ -ne $cycles/$n}).Count){
        throw 'Unbalanced cycle'
    }
    "OK $($case.names) $($first.Count) launches"
}
foreach($bad in @(@{Prefixes=$true;LegacyTrio=$true},@{NextPair=$true;Companion=$true},@{NextPair=$true;LegacyTrio=$true},
        @{NextPair=$true;Prefixes=$true},@{NextPair=$true;NextTrio=$true},@{NextTrio=$true;LegacyTrio=$true},
        @{NextTrio=$true;Companion=$true},@{NextTrio=$true;Prefixes=$true})){
    try{& $planScript -Root $PSScriptRoot @bad | Out-Null;throw 'Accepted incompatible options'}
    catch{if($_.Exception.Message -ne 'Incompatible survey options'){throw}}
}

try{& $planScript -Root $PSScriptRoot -CandidateVersion '0.1.10' | Out-Null;throw 'Accepted invalid candidate version'}
catch{if($_.Exception.Message -ne 'CandidateVersion requires NextTrio or NextPair'){throw}}
