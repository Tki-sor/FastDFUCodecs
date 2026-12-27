# Export aggregate client measurements. No account data, world names, file names or launch arguments.
param([Parameter(Mandatory)][string[]]$GameDir, [string]$Csv, [ValidateRange(0,2)][int]$SurveyRound=0)
$ErrorActionPreference='Stop'
if(!$SurveyRound -and !$Csv){throw 'Specify -Csv for a standalone export'}
function Read-AtmValue([string]$Content, [string]$Pattern) {
    $m=[regex]::Match($Content,$Pattern)
    if (!$m.Success) {throw "Missing measurement $Pattern"}
    return $m.Groups[1].Value
}
function Get-AtmSpan([string]$From, [string]$To) {
    $a=[TimeSpan]::Parse($From,[Globalization.CultureInfo]::InvariantCulture)
    $b=[TimeSpan]::Parse($To,[Globalization.CultureInfo]::InvariantCulture)
    [int](($b.TotalMilliseconds-$a.TotalMilliseconds+86400000)%86400000)
}
$durations=[ordered]@{
    kube_find='KubeJS Server/\]: Found [0-9,]+ recipes .* in '
    kube_events='KubeJS Server/\]: Posted recipe events in '
    ars_unification='ars_unification/\]: Finished processing recipes in '
    jei_ingredients='mezz\.jei\.library\.load\.PluginCaller/\]: Registering ingredients took '
    jei_registration='mezz\.jei\.library\.load\.PluginCaller/\]: Registering recipes took '
    jei_filter='mezz\.jei\.common\.util\.LoggedTimer/\]: Building ingredient filter took '
}
if($SurveyRound){
    $durations['jei_runtime']='mezz\.jei\.library\.load\.PluginCaller/\]: Registering Runtime took '
    $durations['jei_send']='mezz\.jei\.library\.load\.PluginCaller/\]: Sending Runtime took '
}
$units=@{ms=1;milliseconds=1;s=1000;seconds=1000;minutes=60000;min=60000}
$trial=0
$seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
$rows=foreach($item in $GameDir){
    $g=(Get-Item -LiteralPath $item).FullName
    if (!$seen.Add($g)) {throw 'Duplicate trial directory'}
    $trialDir=if($SurveyRound){"$g/trials/$SurveyRound"}else{$g}
    $logFile=if($SurveyRound){"$trialDir/latest.log"}else{"$g/logs/latest.log"}
    $events=Get-Content -Raw -Encoding utf8 -LiteralPath "$trialDir/probe.txt"
    $metadata=Get-Content -Raw -LiteralPath "$trialDir/manifest.txt"
    $hash=Read-AtmValue $metadata 'mod_sha256=(\w+)'
    $probe=Read-AtmValue $metadata 'probe_sha256=(\w+)'
    if ((Get-FileHash -LiteralPath "$g/mods/fastdfuatmprobe.jar").Hash -ne $probe) {throw 'Probe changed'}
    $mod=@(Get-ChildItem -LiteralPath "$g/mods" -Filter 'fastdfucodecs*.jar')
    if ($hash -eq 'none') {
        if ($mod.Count) {throw 'Unexpected mod'}
    } elseif ($mod.Count -ne 1 -or (Get-FileHash -LiteralPath $mod[0].FullName).Hash -ne $hash) {
        throw 'Incorrect mod build'
    }
    $trial++
    $fixer='DataFixerBuilder/\]: \d+ Datafixer optimizations took (\d+) milliseconds\b'
    $patterns=@(
        $fixer,
        'Found [0-9,]+ recipes|Posted recipe events in|Finished processing recipes in|Registering ingredients took|Registering recipes took|Building ingredient filter took',
        'ModLauncher running: args|Launching target .*forgeclient|reached bootstrap stage|Vanilla bootstrap took|Game took|Loaded \d+ recipes|Loaded \d+ advancements|Starting JEI\.\.\.|Starting JEI took|Starting integrated minecraft|Time elapsed:|Saving \d+ Sawmill Recipes|FastDfuTest \d+ (ready|reload_client) '
    )
    if($SurveyRound){$patterns+='Registering Runtime took|Sending Runtime took'}
    $log=Select-String -Encoding utf8 -LiteralPath $logFile -Pattern $patterns
    $text=$log.Line -join [Environment]::NewLine
    $stamp='(\d\d:\d\d:\d\d\.\d\d\d)\].*?'
    $startup=Read-AtmValue $events '(?m)^(\d+) menu\r?$'
    $launch=Read-AtmValue $text ($stamp+'ModLauncher running: args')
    $target=Read-AtmValue $text ($stamp+'Launching target .*forgeclient')
    $bootstrap=Read-AtmValue $text ($stamp+'reached bootstrap stage')
    $static=Read-AtmValue $text ($stamp+'Vanilla bootstrap took')
    $menu=Read-AtmValue $text ($stamp+'Game took')
    $summary=[ordered]@{
        trial=$trial; mode=$(if($hash -eq 'none'){'baseline'}else{'mod'})
        java=(Read-AtmValue $metadata 'java=([^\r\n]+)');record=(Read-AtmValue $metadata 'record=(\w+)')
        menu_ms=$startup;loader_ms=(Get-AtmSpan $launch $target);pre_bootstrap_ms=(Get-AtmSpan $target $bootstrap)
        bootstrap_ms=(Get-AtmSpan $bootstrap $static);post_bootstrap_ms=(Get-AtmSpan $static $menu)
        dfu_ms='';dfu_tail_ms=''
        probe_constructor_ms=(Read-AtmValue $events '(?m)^(\d+) constructor')
        world_present_ms='';entered_ms='';jei_enter_ms='';reload_server_ms='';reload_client_ms='';jei_reload_ms=''
        reload_after_server_ms='';reload_packet_to_ready_ms=''
        request_to_client_ms='';request_delay_ms='';jei_before_ready_ms='';jei_before_reload_client_ms=''
        loaded_recipes='';loaded_advancements='';sawmill_generated='';recipes_ready='';recipes_server='';recipes_client=''
        hooks=(($events -split '\r?\n' | Where-Object { $_ -match ' hook .*true$' }).Count)
        hook_names=(($events -split '\r?\n' | Where-Object { $_ -match ' hook .*true$' } | ForEach-Object {$_ -replace '^\d+ hook |=[a-z]+$',''}) -join '|')
        mod_sha256=$hash;probe_sha256=$probe
    }
    $dfu=[regex]::Matches($text,$stamp+$fixer)
    if($dfu.Count -eq 1){
        # Compare offsets from launch to handle midnight in either order.
        # DFU overlaps other work. Its tail is not necessarily a main thread wait.
        $summary.dfu_ms=[long]$dfu[0].Groups[2].Value
        $summary.dfu_tail_ms=[Math]::Max(0,(Get-AtmSpan $launch $dfu[0].Groups[1].Value)-(Get-AtmSpan $launch $static))
    }
    foreach ($key in $durations.Keys) {
        $summary[$key+'_enter_ms']=''
        $summary[$key+'_reload_ms']=''
        $hits=[regex]::Matches($text,$durations[$key]+'([0-9.]+) (milliseconds|minutes|seconds|min|ms|s)\b')
        if ($hits.Count -eq 2) {
            $summary[$key+'_enter_ms']=[double]$hits[0].Groups[1].Value*$units[$hits[0].Groups[2].Value]
            $summary[$key+'_reload_ms']=[double]$hits[1].Groups[1].Value*$units[$hits[1].Groups[2].Value]
        }
    }
    if ($events -match '(?m)^\d+ menu_only') { [pscustomobject]$summary;continue }
    if ($events -notmatch '(?m)^\d+ done\r?$' -or $events -match '(?m)^\d+ failed '){throw 'Incomplete trial'}
    $n=[int](Read-AtmValue $metadata 'reloads=(\d+)')
    if ($n -ne 1){throw 'This summary is for one reload per process'}
    $summary.world_present_ms=Read-AtmValue $events ' world_present ms=([\d.]+)'
    $summary.entered_ms=Read-AtmValue $events ' ready ms=([\d.]+)'
    $summary.reload_server_ms=Read-AtmValue $events ' reload_server round=1 ms=([\d.]+)'
    $summary.reload_client_ms=Read-AtmValue $events ' reload_client round=1 ms=([\d.]+)'
    $req=[long](Read-AtmValue $events '(?m)^(\d+) reload_request round=1')
    $client=[long](Read-AtmValue $events '(?m)^(\d+) reload_client round=1')
    # Both durations use the same server-side nanoTime origin. The optional
    # packet marker is on the uptime clock, so its interval is millisecond-only.
    $summary.reload_after_server_ms=[math]::Round([double]$summary.reload_client_ms-[double]$summary.reload_server_ms,3)
    if($summary.reload_after_server_ms -lt 0){throw 'Client finished before the server'}
    $packets=@([regex]::Matches($events,'(?m)^(\d+) recipe_update packet=\d+') | ForEach-Object {
        [long]$_.Groups[1].Value
    } | Where-Object {$_ -ge $req -and $_ -le $client})
    if($packets.Count -eq 1){$summary.reload_packet_to_ready_ms=$client-$packets[0]}
    $summary.request_to_client_ms=$client-$req
    # Approximation. Uptime has millisecond resolution and includes probe logging.
    $summary.request_delay_ms=[Math]::Round($client-$req-[double]$summary.reload_client_ms,3)
    $summary.recipes_ready=Read-AtmValue $events ' ready ms=[\d.]+ recipes=(\d+)'
    $summary.recipes_server=Read-AtmValue $events ' reload_server round=1 ms=[\d.]+ recipes=(\d+)'
    $summary.recipes_client=Read-AtmValue $events ' reload_client round=1 ms=[\d.]+ recipes=(\d+)'
    $recipes=[regex]::Matches($text,'RecipeManager[^\r\n]*Loaded (\d+) recipes')
    # The client logs a separate player-specific subset. ATM10's server set exceeds 1,000.
    $advances=[regex]::Matches($text,'AdvancementTree[^\r\n]*Loaded (\d{4,}) advancements')
    if ($recipes.Count -ne 2 -or $advances.Count -ne 2) {throw 'Check server load counts in latest.log'}
    $summary.loaded_recipes=($recipes | ForEach-Object {$_.Groups[1].Value}) -join '/'
    $summary.loaded_advancements=($advances | ForEach-Object {$_.Groups[1].Value}) -join '/'
    if ($text -match 'Saving (\d+) Sawmill Recipes') { $summary.sawmill_generated=$Matches[1] }
    $starts=[regex]::Matches($text,$stamp+'Starting JEI\.\.\.')
    $ends=[regex]::Matches($text,$stamp+'Starting JEI took')
    if ($starts.Count -eq 2 -and $ends.Count -eq 2) {
        $summary.jei_enter_ms=Get-AtmSpan $starts[0].Groups[1].Value $ends[0].Groups[1].Value
        $summary.jei_reload_ms=Get-AtmSpan $starts[1].Groups[1].Value $ends[1].Groups[1].Value
        $readyAt=Read-AtmValue $text ($stamp+'FastDfuTest \d+ ready ')
        $reloadAt=Read-AtmValue $text ($stamp+'FastDfuTest \d+ reload_client ')
        $summary.jei_before_ready_ms=Get-AtmSpan $ends[0].Groups[1].Value $readyAt
        $summary.jei_before_reload_client_ms=Get-AtmSpan $ends[1].Groups[1].Value $reloadAt
        if ($summary.jei_before_ready_ms -gt [double]$summary.entered_ms -or
            $summary.jei_before_reload_client_ms -gt [double]$summary.reload_client_ms) {throw 'JEI timing outside measured interval'}
    }
    [pscustomobject]$summary
}
if($SurveyRound -and !$Csv){$rows;return}
$rows | Export-Csv -Encoding utf8NoBOM -LiteralPath $Csv
$rows | Select-Object trial,mode,menu_ms,dfu_ms,dfu_tail_ms,entered_ms,reload_server_ms,reload_client_ms,hooks
