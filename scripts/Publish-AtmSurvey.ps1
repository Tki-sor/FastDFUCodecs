# Run after finishing all measurements. Outputs anonymous counts, checksums and times only.
param(
    [Parameter(Mandatory)][string]$Root,
    [Parameter(Mandatory)][string]$JavaHome,
    [ValidateRange(1,36)][int]$Blocks=4,
    [switch]$Companion,
    [switch]$Prefixes,
    [switch]$NextPair,
    [switch]$NextTrio,
    [ValidateSet('0.1.9','0.1.10')][string]$CandidateVersion='0.1.9',
    [switch]$AfterGc,
    [switch]$MenuOnly,
    [switch]$ReusePackHashes,
    [string]$RegionTemplate,
    [string]$OutputDirectory=(Join-Path $PSScriptRoot '../docs'),
    [switch]$LegacyTrio,
    [int[]]$BlockOrder
)
$ErrorActionPreference='Stop'
if($Prefixes){$Companion=$true}
$java=(Get-Item -LiteralPath "$JavaHome/bin/java.exe").FullName
$survey=@{Root=$Root;Blocks=$Blocks;Companion=$Companion;MenuOnly=$MenuOnly;LegacyTrio=$LegacyTrio;Prefixes=$Prefixes;NextPair=$NextPair;NextTrio=$NextTrio;CandidateVersion=$CandidateVersion}
$plan=& "$PSScriptRoot/AtmSurveyPlan.ps1" @survey
# Whole blocks can be repeated after an interruption. Require the operator
# to declare that chronology explicitly and keep every within-block position.
if(!$PSBoundParameters.ContainsKey('BlockOrder')){$BlockOrder=1..$Blocks}
if($BlockOrder.Count -ne $Blocks -or
   (($BlockOrder | Sort-Object) -join ',') -cne ((1..$Blocks) -join ',')){
    throw 'BlockOrder must include each planned block exactly once'
}
$chronology=@(foreach($index in $BlockOrder){$plan | Where-Object block -eq $index})
if($chronology.Count -ne $plan.Count){throw 'Incomplete block order'}
$versions=@($plan.version | Where-Object {$_ -notin 'none','opcodes','prefixes'} | Sort-Object -Property {[version]$_} -Unique)
$candidate=$versions[-1]
$base=Join-Path $OutputDirectory "evidence/$candidate"
$out=if($Prefixes){Join-Path $base 'prefixes'}elseif($Companion){Join-Path $base 'companion'}elseif($MenuOnly){Join-Path $base 'menu'}else{Join-Path $base 'direct'}
New-Item -ItemType Directory -Path $out -Force|Out-Null
$digests=@{none='none'}
foreach($version in $versions){
    $mod="$PSScriptRoot/../build/libs/fastdfucodecs-$version-experimental+1.21.1-neoforge.jar"
    $digests[$version]=(Get-FileHash -LiteralPath $mod).Hash
}
if($Companion){
    $digests['opcodes']=$digests[$candidate]
    $agent=(Get-FileHash -LiteralPath "$PSScriptRoot/../build/optional/fastdfu-opcodes-$candidate-experimental.jar").Hash
    if($Prefixes){
        $digests['prefixes']=$digests[$candidate]
        $prefixHash=(Get-FileHash -LiteralPath "$PSScriptRoot/../build/optional/fastdfu-prefixes-0.1.9-experimental.jar").Hash
        $prefixRows=[Collections.Generic.List[object]]::new()
    }
}
$probeName=if($AfterGc){'aftergc.jar'}else{'observe.jar'}
$probe=(Get-FileHash -LiteralPath "$PSScriptRoot/../build/atm/$probeName").Hash
$identity=@{}
$launch=$null
$sameArguments=$null
$codePage=[int](Get-ItemPropertyValue -LiteralPath 'HKLM:\SYSTEM\CurrentControlSet\Control\Nls\CodePage' -Name ACP)
$encoding=[Text.Encoding]::GetEncoding($codePage)
foreach($t in $chronology){
    $dir=$t.game
    $trial="$dir/trials/$($t.round)"
    $m=ConvertFrom-StringData -StringData (Get-Content -LiteralPath "$trial/manifest.txt" -Raw)
    $log=Get-Content -LiteralPath "$trial/probe.txt"
    if(($m.after_gc -ceq 'True') -ne [bool]$AfterGc -or
            @($log -cmatch '^\d+ retained ').Count -ne [int][bool]$AfterGc){throw "Wrong post-check observer in $trial"}
    $expected=if($t.version -eq 'opcodes'){$agent}elseif($t.version -eq 'prefixes'){$prefixHash}else{'none'}
    if($m.probe_sha256 -cne $probe -or $m.mod_sha256 -cne $digests[$t.version] -or $m.agent_sha256 -cne $expected -or
        $m.java_sha256 -cne (Get-FileHash -LiteralPath $java).Hash -or $m.exit_code -ne '0' -or
        $m.record -ne 'False' -or $m.verify -ne 'False' -or $m.verify_models -ne 'False' -or $m.verify_pack_paths -eq 'True' -or
        ($log -cmatch '^\d+ (stats|diagnostics|failed|inventory_error|model_set) ') -or
        (Test-Path -LiteralPath "$trial/client.jfr")){throw "Unverified run $trial"}
    if($t.version -in 'opcodes','prefixes' -and
       (!(Select-String -LiteralPath "$trial/stderr.log","$trial/console.log" -SimpleMatch '[fastdfu-opcodes] cached opcode names' -Quiet) -or
         (Get-FileHash -LiteralPath "$dir/opcodes.jar").Hash -cne $expected)){throw "Agent inactive in $trial"}
    if($t.version -eq 'prefixes'){
        $counts=& "$PSScriptRoot/Read-AtmPrefixes.ps1" -Trial $trial
        $prefixRows.Add([pscustomobject]@{block=$t.block;round=$t.round;snapshots=$counts.snapshots;
                scans=$counts.scans;skipped=$counts.skipped;targets=$counts.targets;
                target_skipped=$counts.targetSkipped;target_fallback=$counts.targetFallback})
    }
    if($m.args_sha256 -cne (Get-FileHash -LiteralPath "$dir/launch.args").Hash){throw 'Changed launch file'}
    if($t.round -eq 1){
        if([long]$m.cache_before_bytes -ne 0 -or ($m.cache_before_sha256 -and $m.cache_before_sha256 -cne 'none')){throw 'Prior cache'}
        $prefix=(Get-Item -LiteralPath $dir).FullName.Replace('\','/')
        $argsText=[IO.File]::ReadAllText("$dir/launch.args",$encoding)
        if(!$argsText.Contains($prefix)){throw 'Unexpected game directory'}
        $normalized=$argsText.Replace($prefix,'<isolated-directory>')
        if($null -eq $sameArguments){$sameArguments=$normalized}
        if($sameArguments -cne $normalized){throw "Inconsistent launch settings in $dir"}
        $identity[$t.game]=$m
    }else{
        $old=$identity[$t.game]
        if($old.cache_after_bytes -ne $m.cache_before_bytes -or $old.args_sha256 -cne $m.args_sha256 -or
           ($m.cache_before_sha256 -and $m.cache_before_sha256 -cne $old.cache_after_sha256) -or
           $old.level_sha256 -cne $m.level_sha256){throw 'Game or save changed between first and second JVM'}
    }
    # Verify every start in the declared order, including block boundaries.
    $stamp=[DateTimeOffset]::Parse($m.start)
    if($launch -and $launch -ge $stamp){throw 'Check process order'}
    $launch=$stamp
}
$orderRows=for($i=0;$i -lt $BlockOrder.Count;$i++){
    [pscustomobject]@{sequence=$i+1;block=$BlockOrder[$i]}
}
$orderRows|Export-Csv -LiteralPath "$out/block-order.csv" -Encoding utf8NoBOM
& "$PSScriptRoot/Read-AtmSurvey.ps1" @survey -Output $out
if($AfterGc){
    $counts=foreach($group in (Import-Csv -LiteralPath "$out/trials.csv"|Group-Object round,version)){
        $complete=@($group.Group|Where-Object {[long]$_.postcheck_heap_bytes -gt 0}).Count
        if($complete -ne $group.Count){
            Write-Warning "Post-check GC results missing in $($group.Name). Only complete paired series are summarized."
        }
        [pscustomobject]@{round=$group.Group[0].round;version=$group.Group[0].version;
            launches=$group.Count;complete=$complete;missing=$group.Count-$complete}
    }
    $counts|Export-Csv -LiteralPath "$out/postcheck-counts.csv" -Encoding utf8NoBOM
}
if($Prefixes){
    if($prefixRows.Count -ne 2*$Blocks){throw 'Missing prefix checks'}
    $prefixRows|Export-Csv -LiteralPath "$out/prefix-counts.csv" -Encoding utf8NoBOM
}
$models=Import-Csv -LiteralPath "$out/models.csv"
foreach($key in 'blocks','items','blocksTypes','itemsTypes','generated','generatedKeys','states','overrides','overridesKeys'){
    if(!$models[0].$key -or @($models.$key|Sort-Object -Unique).Count -ne 1){throw "Model check failed for $key"}
}
if(@($models|Where-Object {[int]$_.stateCountDifferences -ne 0}).Count){throw 'Model generation dropped states'}
# Key membership is invariant. Different processes can visit a property's
# values in different orders, including in the 0.1.5 control. Record all
# variants here and check order within a JVM in AtmModelCheck.verifySet().
$variantCounts=foreach($label in @('all')+@($models.version|Sort-Object -Unique)){
    $rows=if($label -eq 'all'){@($models)}else{@($models|Where-Object version -eq $label)}
    $rows=@($rows)
    foreach($key in 'generatedOrder','overridesTypes','permanentKeys','permanentTypes'){
        if(@($rows|Where-Object {$_.$key -cnotmatch '^[a-fA-F0-9]{64}$'}).Count){throw "Missing $key"}
    }
    $permanent=$rows.permanent|ForEach-Object {[int]$_}|Measure-Object -Minimum -Maximum
    [pscustomobject]@{version=$label;runs=$rows.Count;generated_keys=@($rows.generatedKeys|Sort-Object -Unique).Count;
        generated_orders=@($rows.generatedOrder|Sort-Object -Unique).Count;override_keys=@($rows.overridesKeys|Sort-Object -Unique).Count;
        override_types=@($rows.overridesTypes|Sort-Object -Unique).Count;permanent_min=$permanent.Minimum;
        permanent_max=$permanent.Maximum;permanent_key_sets=@($rows.permanentKeys|Sort-Object -Unique).Count;
        permanent_type_sets=@($rows.permanentTypes|Sort-Object -Unique).Count}
}
$variantCounts|Export-Csv -LiteralPath "$out/model-checks.csv" -Encoding utf8NoBOM
foreach($s in Import-Csv -LiteralPath "$out/trials.csv"){
    $hooks=if($s.version -eq 'none'){0}else{8}
    if([int]$s.hooks -ne $hooks){throw 'Unexpected number of active game hooks'}
    if($s.entered_ms -and (!$s.jei_enter_ms -or !$s.jei_reload_ms -or $s.recipes_client -ne $s.recipes_server)){
        throw 'Missing JEI marker or check client/server recipe counts'
    }
}
$opts=@('-XX:ActiveProcessorCount=2','-Xmx540m')
& $java @opts "$PSScriptRoot/AtmSurveyIssues.java" $Root $out
if($LASTEXITCODE){throw 'Survey issue audit failed'}
& $java @opts "$PSScriptRoot/AtmSurveyStats.java" --issues $out
if($LASTEXITCODE){throw 'Summary calculation failed'}
if(!$Companion -and !$MenuOnly){
    & $java @opts "$PSScriptRoot/AtmLootWindows.java" $Root $out
    if($LASTEXITCODE){throw 'Loot phase audit failed'}
    if($RegionTemplate){
        & $java @opts "$PSScriptRoot/AtmRegionFiles.java" $Root $out $RegionTemplate
        if($LASTEXITCODE){throw 'Region file audit failed'}
    }
    $inventory=@(Import-Csv -LiteralPath "$out/recipes.csv")
    $arms=if($NextPair){$versions}else{@('none')+$versions}
    if($inventory.Count -ne $arms.Count*$Blocks){throw 'Missing post-reload JEI samples'}
    foreach($i in $inventory){
        if([long]$i.keys -le 0 -or [long]$i.links -le 0 -or [int]$i.smeltingLinks -le 0 -or
            [int]$i.smeltingRecipes -le 0){throw 'Empty JEI index'}
    }
    $indexes=foreach($type in 'smelting','blasting','smoking','stonecutting','crafting','cutting','cooking','crushing'){
        $ids=$type+'Ids'
        $index=$type+'Index'
        $n=$type+'Recipes'
        $links=$type+'Links'
        foreach($i in $inventory){
            if($i.$ids -cnotmatch '^[0-9a-f]{64}$' -or $i.$index -cnotmatch '^[0-9a-f]{64}$' -or
                $i.$n -notmatch '^\d+$' -or $i.$links -notmatch '^\d+$'){throw "Incomplete $type check"}
        }
        foreach($v in @('all')+$arms){
            $group=if($v -eq 'all'){$inventory}else{@($inventory|Where-Object version -eq $v)}
            $counts=$group.$n|ForEach-Object {[long]$_}|Measure-Object -Minimum -Maximum
            $sizes=$group.$links|ForEach-Object {[long]$_}|Measure-Object -Minimum -Maximum
            [pscustomobject]@{
                type=$type; version=$v; runs=@($group).Count
                recipes_min=$counts.Minimum; recipes_max=$counts.Maximum
                links_min=$sizes.Minimum; links_max=$sizes.Maximum
                id_digests=@($group.$ids|Sort-Object -Unique).Count
                index_digests=@($group.$index|Sort-Object -Unique).Count
            }
        }
    }
    $indexes|Export-Csv -LiteralPath "$out/jei-checks.csv" -Encoding utf8NoBOM
    $report=& $java @opts "$PSScriptRoot/AtmSurveyRecipes.java" $Root $out $Blocks @arms
    if($LASTEXITCODE){throw 'Recipe comparison failed'}
    $report|Tee-Object -FilePath "$out/recipe-summary.txt"
    if($AfterGc){
        & "$PSScriptRoot/crafting/Check-AtmCrafting.ps1" -Root $Root -Report $out -JavaHome $JavaHome
    }
}
$dirs=@($plan|Where-Object round -eq 1|ForEach-Object game)
if(!$ReusePackHashes){
    & "$PSScriptRoot/Check-AtmPack.ps1" -GameDir $dirs -Csv "$out/packs.csv"
}
$packs=Import-Csv -LiteralPath "$out/packs.csv"
if($packs.Count -ne $dirs.Count -or @($packs.sha256_of_sorted_sha256|Sort-Object -Unique).Count -ne 1){
    throw 'Missing or inconsistent game hashes'
}
if(!$Companion -and !$MenuOnly){
    # Join on all three fields. CSV order need not match the display order.
    $flags=@{}
    foreach($issue in Import-Csv -LiteralPath "$out/issues.csv"){
        $key=$issue.block,$issue.round,$issue.version -join '/'
        if($flags.ContainsKey($key) -or $issue.sync_issue -cnotmatch '^[01]$'){throw 'Invalid HTML sync flag'}
        $flags[$key]=[int]$issue.sync_issue
    }
    $htmlTrials=@(Import-Csv -LiteralPath "$out/trials.csv")
    foreach($row in $htmlTrials){
        $key=$row.block,$row.round,$row.version -join '/'
        if(!$flags.ContainsKey($key)){throw 'Missing HTML sync flag'}
        $row | Add-Member -NotePropertyName sync_issue -NotePropertyValue $flags[$key]
        $flags.Remove($key)
    }
    if($flags.Count){throw 'Extra HTML sync flags'}
    $loot=@{}
    foreach($r in Import-Csv -LiteralPath "$out/loot-windows.csv"){
        if($r.phase -cne 'reload_server'){continue}
        $key=$r.block,$r.round,$r.version -join '/'
        if($loot.ContainsKey($key) -or $r.contained -cnotmatch '^[01]$' -or
            $r.map_with_force -cnotmatch '^[0-9]+$' -or ($r.contained -eq '1' -and
            ($r.loot_ms -cnotmatch '^[0-9]+$' -or [long]$r.loot_ms -gt [double]$r.phase_ms))){
            throw 'Invalid HTML loot data'
        }
        $loot[$key]=$r
    }
    $regions=@{}
    if($RegionTemplate){
        foreach($r in Import-Csv -LiteralPath "$out/region-files.csv"){
            $key=$r.block,$r.round,$r.version -join '/'
            if($regions.ContainsKey($key) -or $r.new_zero -cnotmatch '^[0-9]+$' -or
                $r.missing_slots -cnotmatch '^[0-9]+$'){throw 'Invalid HTML region data'}
            $regions[$key]=$r
        }
    }
    foreach($row in $htmlTrials){
        if($row.round -ne '2'){continue}
        $key=$row.block,$row.round,$row.version -join '/'
        if(!$loot.ContainsKey($key) -or [double]$loot[$key].phase_ms -ne [double]$row.reload_server_ms){
            throw 'Missing or inconsistent HTML loot phase'
        }
        $duration=if($loot[$key].contained -eq '1'){[long]$loot[$key].loot_ms}
        $row|Add-Member -NotePropertyName loot_scan_ms -NotePropertyValue $duration
        $row|Add-Member -NotePropertyName loot_map_force -NotePropertyValue ([int]$loot[$key].map_with_force)
        $loot.Remove($key)
        if($RegionTemplate){
            if(!$regions.ContainsKey($key)){throw 'Missing HTML region data'}
            $row|Add-Member -NotePropertyName region_new_zero -NotePropertyValue ([int]$regions[$key].new_zero)
            $row|Add-Member -NotePropertyName region_missing_slots -NotePropertyValue ([int]$regions[$key].missing_slots)
            $regions.Remove($key)
        }
    }
    if($loot.Count -or $regions.Count){throw 'Extra HTML world data'}
    $data=$htmlTrials|ConvertTo-Json -Compress -AsArray
    $summary=@(Import-Csv -LiteralPath "$out/summary.csv")|ConvertTo-Json -Compress -AsArray
    $windows=@(Import-Csv -LiteralPath "$out/startup-windows.csv" | Select-Object block,round,version,window,wall_ms,cpu_ms)
    if($windows.Count -ne $plan.Count*15){throw 'Missing startup windows'}
    $timings=$windows|ConvertTo-Json -Compress -AsArray
    $html=if($NextPair){'atm-pair.html'}elseif($NextTrio){"atm-$candidate.html"}else{'atm-survey.html'}
    $template=Get-Content -LiteralPath "$PSScriptRoot/AtmSurveyReport.html" -Encoding utf8 -Raw
    if($NextPair -or $NextTrio){$template=$template.Replace('href="atm-survey.md"',('href="atm-'+$candidate+'.md"'))}
    if($data.Contains('<') -or $summary.Contains('<') -or $timings.Contains('<')){throw 'Unexpected text in numerical survey'}
    $template.TrimEnd().Replace('__TRIALS__',$data).Replace('__SUMMARY__',$summary).Replace('__WINDOWS__',$timings) |
        Set-Content -LiteralPath "$OutputDirectory/$html" -Encoding utf8NoBOM
}
