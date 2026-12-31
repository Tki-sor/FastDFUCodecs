# Run the packaged empty-map checks and optional paired CPU and allocation benchmark.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Java21,
    [Parameter(Mandatory)][string]$Java25,
    [Parameter(Mandatory)][string]$Libraries,
    [Parameter(Mandatory)][string]$Mods,
    [Parameter(Mandatory)][string]$Merged,
    [string]$Actual,
    [string]$ModJar="$PSScriptRoot/../build/libs/fastdfucodecs-0.1.10-experimental+1.21.1-neoforge.jar",
    [ValidateRange(10000,5000000)][int]$Reps=1000000,
    [switch]$Benchmark
)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$base=(Get-Item -LiteralPath $Libraries).FullName
$modsRoot=(Get-Item -LiteralPath $Mods).FullName
$core=(Get-Item -LiteralPath $ModJar).FullName
$mergedJar=(Get-Item -LiteralPath $Merged).FullName
if($Actual){
    $actualClass=(Get-Item -LiteralPath $Actual).FullName
    if((Get-FileHash -LiteralPath $actualClass).Hash -cne '741188F228113A59CB6C7DBC5956D35F5EDFBC692CC35924FC2267CA03080895'){
        throw 'Unexpected ATM10 class export'
    }
}
$asm=@('asm','asm-tree','asm-util','asm-commons','asm-analysis')|ForEach-Object {"$base/org/ow2/asm/$_/9.10.1/$_-9.10.1.jar"}
$mix="$base/net/fabricmc/sponge-mixin/0.16.4+mixin.0.8.7/sponge-mixin-0.16.4+mixin.0.8.7.jar"
$fu="$base/it/unimi/dsi/fastutil/8.5.12/fastutil-8.5.12.jar"
$client="$base/net/neoforged/neoforge/21.1.259/neoforge-21.1.259-client.jar"
$srg="$base/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-srg.jar"
$ferrite="$modsRoot/ferritecore-7.0.3-neoforge.jar"
$lithium=@(Get-ChildItem -LiteralPath $modsRoot -File|Where-Object {$_.Name.EndsWith('lithium-neoforge-0.15.4+mc1.21.1.jar')})
if($lithium.Count -ne 1){throw 'Expected Lithium 0.15.4'}
$deps=@($core,$mix,$fu,$lithium[0].FullName,$ferrite)+$asm
$games=@{'238'=@($mergedJar);'259'=@($client,$srg)}
foreach($file in ($deps+$games['238']+$games['259'])){if(!(Test-Path -LiteralPath $file -PathType Leaf)){throw 'Missing classpath item'}}
$work=(New-Item -ItemType Directory -Path "$PSScriptRoot/../build/check-restore-$([guid]::NewGuid().ToString('N'))").FullName
$classes=(New-Item -ItemType Directory -Path "$work/classes").FullName
"Check output $work"
$src=@("$PSScriptRoot/CheckEmptyMap.java")
$limits=@('-Xmx256m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2')
$compile=@($limits|ForEach-Object {"-J$_"})+@('-J-XX:TieredStopAtLevel=1','-J-Duser.language=en','--release','21','-encoding','UTF-8','-proc:none')
$sep=[IO.Path]::PathSeparator
& "$Java21/bin/javac" @compile -cp (($deps+$games['238']) -join $sep) -d $classes @src *> "$work/compile.log"
if($LASTEXITCODE){
    Get-Content "$work/compile.log" -Tail 18
    throw 'Restore fixture compile failed'
}
$summary=@("mod_sha256=$((Get-FileHash -LiteralPath $core).Hash) packaged=True")
$rows=@()
$flags=@{measure=@('measure');restore=@('restore');debug=@('restore');off=@('off');parent=@('off');global=@('off');bench=@('bench')}
$verify=$limits+@('-Xverify:all','-XX:TieredStopAtLevel=1')
Push-Location -LiteralPath $work
try{
    foreach($ver in 21,25){
        $jdk=if($ver -eq 21){$Java21}else{$Java25}
        foreach($game in '238','259'){
            $cp=(@($classes)+$deps+$games[$game]) -join $sep
            $modes=@('measure','restore','debug','off','parent','global')
            if($Benchmark -and $game -eq '259'){$modes+='bench'}
            foreach($mode in $modes){
                $opt=$verify
                $arguments=$flags[$mode]
                switch($mode){
                    'debug' {$opt+='-Dfastdfucodecs.diagnostics=true'}
                    'off' {$opt+='-Dfastdfucodecs.emptyRestore=false'}
                    'parent' {$opt+='-Dfastdfucodecs.emptyMap=false'}
                    'global' {$opt+='-Dfastdfucodecs.enabled=false'}
                    'bench' {$opt=$limits+@('-Xverify:all',"-Dcheck.restore.reps=$Reps")}
                }
                if($Actual -and $mode -in 'restore','debug'){$arguments+=@($actualClass)}
                $name="$ver-$game-$mode"
                & "$jdk/bin/java" @opt -cp $cp dev.fastdfu.transform.CheckEmptyMap @arguments > "$name.log" 2> "$name.err"
                if($LASTEXITCODE){
                    Get-Content "$name.err" -Tail 11
                    throw "Failed $name"
                }
                $result=@(Get-Content "$name.log")
                if(!$result.Count -or $result[-1] -cnotmatch '^(restore pairs=10 |restore off passed|ok pairs=20 )'){throw "Incomplete $name"}
                if($Actual -and $mode -in 'restore','debug' -and $result -cnotcontains 'observed=2 flags=compressed,expanded verified=2'){throw 'Actual class not verified'}
                $summary+="$name $($result[-1])"
                if($mode -eq 'bench'){
                    $parsed=@($result|Where-Object {$_ -cmatch '^bench,(21|25),[1-8],[12],\d+,(base|candidate),\d+,\d+,\d+$'})
                    if($parsed.Count -ne 16){throw "Missing observations $name"}
                    $rows+=@($parsed|ForEach-Object {$_.Substring(6)})
                }
            }
        }
    }
}finally{Pop-Location}
$summary|Set-Content -LiteralPath "$work/checks.txt" -Encoding ascii
$summary|Where-Object {$_ -cmatch '^(mod_sha|[0-9]+-259-(restore|debug|bench))'}
if($Benchmark){
    $obs=@('jdk,pair,position,cycles,version,cpu_ns,wall_ns,bytes')+$rows
    $obs|Set-Content -LiteralPath "$work/times.csv" -Encoding ascii
    $obj=@($obs|ConvertFrom-Csv)
    if($obj.Count -ne 32){throw 'Missing trials'}
    foreach($jdk in 21,25){
        foreach($mode in 'base','candidate'){
            $group=@($obj | Where-Object {$_.jdk -eq $jdk -and $_.version -eq $mode})
            if($group.Count -ne 8){throw 'Incomplete arm'}
            $cpu=[math]::Round(($group | Measure-Object cpu_ns -Average).Average/$Reps,3)
            $bytes=[math]::Round(($group | Measure-Object bytes -Average).Average/$Reps,3)
            "$jdk $mode cycles=$Reps n=8 mean_cpu_ns_per_cycle=$cpu mean_bytes_per_cycle=$bytes"
        }
    }
}
"complete"|Set-Content -LiteralPath "$work/complete" -Encoding ascii -NoNewline
