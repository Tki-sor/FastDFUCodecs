# Analyze the instrumented clients separately from Measure-AtmSurvey.
# The first two recordings can use Run-AtmClient's flat layout, or trials/1.
param(
    [Parameter(Mandatory)][string]$Root,
    [Parameter(Mandatory)][string]$JavaHome,
    [string]$OutputDirectory=(Join-Path $PSScriptRoot '../docs/evidence/0.1.8'),
    [string]$WorkDirectory=(Join-Path $PSScriptRoot '../build/atm-profiles'),
    [string]$VerificationDirectory='profile8-verify'
)
$ErrorActionPreference='Stop'
$java=(Get-Item -LiteralPath "$JavaHome/bin/java.exe").FullName
$opts=@('-XX:ActiveProcessorCount=1','-Xmx780m','-XX:+UseSerialGC')
$inputs=@()
$stages=@()
$windows=@()
$metrics=@()
$points=@()
$versions=[ordered]@{'none'='profile0'; '0.1.6'='profile6'; '0.1.7'='profile-release'; '0.1.8'='profile8-release'; 'opcodes'=$VerificationDirectory}
$agent=(Get-FileHash -LiteralPath "$PSScriptRoot/../build/optional/fastdfu-opcodes-0.1.8-experimental.jar").Hash
foreach($d in $OutputDirectory,$WorkDirectory){New-Item -ItemType Directory -Path $d -Force|Out-Null}
foreach($key in $versions.Keys){
    $g=Join-Path $Root $versions[$key]
    $n=[int](Test-Path -LiteralPath "$g/trials/1/probe.txt")
    $dir=if($n){"$g/trials/1"}else{$g}
    $logs=Get-Content -LiteralPath "$dir/probe.txt"
    & "$PSScriptRoot/Read-AtmTrial.ps1" -GameDir $g -SurveyRound $n -Csv "$WorkDirectory/$key.csv"|Out-Null
    $row=Import-Csv -LiteralPath "$WorkDirectory/$key.csv"
    $log="$dir/latest.log"
    if(!(Test-Path -LiteralPath $log)){$log="$dir/logs/latest.log"}
    $timing=& "$PSScriptRoot/Atm-PostStages.ps1" -Log $log -UntilMenu
    if($timing.post_bootstrap_ms -ne [int]$row.post_bootstrap_ms){throw "Stage discrepancy for $key"}
    $windows+=$timing|Select-Object @{n='version';e={$key}},*
    $expected=if($key -eq 'none'){'none'}else{
        $v=if($key -eq 'opcodes'){'0.1.8'}else{$key}
        (Get-FileHash -LiteralPath "$PSScriptRoot/../build/libs/fastdfucodecs-$v-experimental+1.21.1-neoforge.jar").Hash
    }
    if($row.mod_sha256 -cne $expected -or $row.record -cne 'True' -or !$row.entered_ms -or !$row.reload_client_ms -or
        !($logs -cmatch '^\d+ done$') -or !(Test-Path -LiteralPath "$dir/client.jfr")){
        throw "Missing or inconsistent diagnostic recording for $key"
    }
    if($key -in '0.1.7','0.1.8'){
        $meta=Get-Content -LiteralPath "$dir/manifest.txt"
        foreach($m in "version=$key",'exit_code=0','verify=False','verify_models=False','agent_sha256=none'){
            if($meta -cnotcontains $m){throw "Expected $m in regular profile metadata"}
        }
    }elseif($key -eq 'opcodes'){
        $meta=Get-Content -LiteralPath "$dir/manifest.txt"
        foreach($m in 'version=opcodes','exit_code=0','verify=True','verify_models=True',"agent_sha256=$agent"){
            if($meta -cnotcontains $m){throw "Expected $m in diagnostic metadata"}
        }
        if(!(Select-String -LiteralPath "$dir/stderr.log","$dir/console.log" -SimpleMatch '[fastdfu-opcodes] cached opcode names' -Quiet)){
            throw 'Missing opcode companion'
        }
        $checks=@($logs -cmatch '^\d+ stats \[fastdfucodecs\] ap4 ')
        if($checks.Count -ne 3 -or $checks[-1] -cnotmatch '\bMIP_TABLE=1\b' -or
            $checks[-1] -cnotmatch '\bMIP_CHECKED=[1-9]\d*\b' -or $checks[-1] -cnotmatch '\bMIP_MISMATCH=0\b' -or
            $checks[-1] -cnotmatch '\bTOOLTIP_VERIFIED=[1-9]\d*\b' -or $checks[-1] -cnotmatch '\bTOOLTIP_MISMATCH=0\b'){
            throw 'Check for differences in mipmap colors or component tooltips'
        }
        $sets=@($logs -cmatch '^\d+ model_set ')
        if($sets.Count -ne 1 -or $sets[0] -cnotmatch '^\d+ model_set implementation=dev\.fastdfu\.ModelLocations expected=([1-9]\d*) actual=\1 registered=[1-9]\d* missing=0 extra=0 differentPositions=0 beforeAssets=0$'){
            throw 'Inspect the dynamic model keys and iteration order'
        }
    }
    if(($key -in '0.1.8','opcodes') -and
       !(Select-String -LiteralPath "$dir/console.log","$dir/stderr.log" -SimpleMatch '[fastdfucodecs] transformed net.minecraft.util.datafix.DataFixers' -Quiet)){
        throw "Bootstrap adjustment not applied in $key"
    }
    $adjusted=Test-Path -LiteralPath "$g/observed-thread.jsonl"
    if($adjusted -and $key -ne '0.1.7'){throw "Unexpected intervention in $key"}
    $inputs+=@($key,$dir)
    $stages+=$row|Select-Object @{n='version';e={$key}},@{n='manual_bootstrap_intervention';e={$adjusted}},* -ExcludeProperty trial,mode,hook_names,jei_runtime_enter_ms,jei_runtime_reload_ms,jei_send_enter_ms,jei_send_reload_ms
    # Keep only the named counters, never arbitrary test logs or recording contents.
    foreach($l in $logs){
        if($l -cmatch '^\d+ (?:stats \[fastdfucodecs\] ap4|cache|model_set|inventory|recipe_ids)(?: [A-Za-z_0-9]+=[A-Za-z_.0-9]+)+$'){
            $points+="version=$key $l"
        }
    }
    $csv="$WorkDirectory/work-$key.csv"
    & $java @opts "$PSScriptRoot/AtmWorkload.java" $dir $csv
    if($LASTEXITCODE){throw "Profile analysis failed for $key"}
    $all=Import-Csv -LiteralPath $csv
    foreach($phase in 'menu','entry','reload','request_to_server','after_server'){
        $data=@($all|Where-Object phase -eq $phase)
        $samples=@($data|Where-Object {$_.axis -in 'all','class_partition'})
        if($samples.symbol -notcontains 'total'){throw "Missing $phase"}
        foreach($group in 'transform_owner','opcode_caller','linear_caller','initializer_nearest','jei_nearest','tooltip_stack'){
            $groupData=@($data|Where-Object axis -eq $group)
            foreach($field in 'cpu','alloc_bytes'){
                $samples+=@($groupData|Where-Object {[long]$_.$field -gt 0}|
                    Sort-Object @{Expression={[long]$_.$field};Descending=$true},symbol|Select-Object -First 10)
            }
        }
        $metrics+=@($samples|Sort-Object axis,symbol -Unique|Select-Object @{n='version';e={$key}},phase,axis,symbol,cpu,alloc_bytes)
    }
    $overall=@($all|Where-Object {$_.axis -eq 'all' -and $_.symbol -eq 'total'})
    foreach($field in 'cpu','alloc_bytes'){
        $combined=($overall|Where-Object phase -in 'request_to_server','after_server'|Measure-Object -Property $field -Sum).Sum
        if($combined -ne [long]($overall|Where-Object phase -eq 'reload').$field){throw "Reload totals disagree for $key"}
    }
    Write-Host "Parsed $key"
}
$targets="$PSScriptRoot/../src/main/resources/fastdfucodecs/factory-targets.properties"
& $java @opts "$PSScriptRoot/AtmClassProfile.java" --survey $targets "$WorkDirectory/classes.csv" @inputs
if($LASTEXITCODE){throw 'Class profile analysis failed'}
& $java @opts "$PSScriptRoot/AtmSystemProfile.java" "$WorkDirectory/profile-system.csv" @inputs
if($LASTEXITCODE){throw 'JVM load analysis failed'}
& $java @opts "$PSScriptRoot/AtmWaitProfile.java" "$WorkDirectory/waits.csv" @inputs
if($LASTEXITCODE){throw 'JVM wait analysis failed'}
if(@($points -cmatch ' stats ').Count -ne 12 -or @($points -cmatch ' model_set ').Count -ne 1 -or
    @($points -cmatch ' inventory ').Count -ne 3){throw 'Incomplete diagnostic probes'}
foreach($file in 'classes.csv','profile-system.csv','waits.csv'){
    Copy-Item -LiteralPath "$WorkDirectory/$file" -Destination "$OutputDirectory/$file"
}
$points|Set-Content -LiteralPath "$OutputDirectory/diagnostics.txt" -Encoding ascii
$stages|Export-Csv -LiteralPath "$OutputDirectory/profile-stages.csv" -Encoding utf8NoBOM
$windows|Export-Csv -LiteralPath "$OutputDirectory/profile-windows.csv" -Encoding utf8NoBOM
$metrics|Export-Csv -LiteralPath "$OutputDirectory/profile.csv" -Encoding utf8NoBOM
$stages|Select-Object version,menu_ms,entered_ms,reload_client_ms,hooks
